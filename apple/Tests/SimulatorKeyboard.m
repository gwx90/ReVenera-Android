// Xcode 27 simulator QA only. Adapted from the idb simulator keyboard transport
// https://github.com/meta/idb/commit/2ada75055661c33eb7f6a47b2c36be2966da3864
/*
MIT License

Copyright (c) Meta Platforms, Inc. and affiliates.

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
*/

// Standalone macOS test tool, deliberately outside the application and XCTest targets.
// The simulator treats some XCTest keystrokes as software input. Full Keyboard
// Access requires a hardware keyboard. Keep one attached for this test run only.
#import <Foundation/Foundation.h>
#import <dlfcn.h>
#import <unistd.h>
#import <xpc/xpc.h>

// These are simulator implementation details. Fail the test on incompatible Xcodes.
@interface NSObject (SimulatorKeyboard)
+ (id)sharedServiceContextForDeveloperDir:(NSString *)dir error:(NSError **)error;
- (id)defaultDeviceSetWithError:(NSError **)error;
- (NSDictionary *)devicesByUDID;
- (mach_port_t)lookup:(NSString *)service error:(NSError **)error;
@end

static void require(BOOL ok, const char *message) {
    if (!ok) {
        fprintf(stderr, "Simulator keyboard: %s\n", message);
        exit(1);
    }
}

// CoreDevice encodes HID properties as tagged values. The service ID is unsigned.
static xpc_object_t encode(id value) {
    if ([value isKindOfClass:NSNumber.class]) return xpc_int64_create([value longLongValue]);
    if ([value isKindOfClass:NSString.class]) return xpc_string_create([value UTF8String]);
    if ([value isKindOfClass:NSData.class]) return xpc_data_create([value bytes], [value length]);
    if ([value isKindOfClass:NSArray.class]) {
        xpc_object_t array = xpc_array_create(NULL, 0);
        for (id item in value) xpc_array_append_value(array, encode(item));
        return array;
    }
    xpc_object_t dict = xpc_dictionary_create(NULL, NULL, 0);
    for (NSString *key in value) {
        if ([key isEqual:@"uint"] || [key isEqual:@"_1"]) {
            xpc_dictionary_set_uint64(dict, key.UTF8String, [value[key] unsignedLongLongValue]);
        } else {
            xpc_dictionary_set_value(dict, key.UTF8String, encode(value[key]));
        }
    }
    return dict;
}

static xpc_object_t request(NSString *operation, NSDictionary *args) {
    xpc_object_t message = encode(@{@"payload": @{operation: args}});
    xpc_dictionary_set_bool(message, "isBarrier", false);
    return message;
}

static xpc_connection_t attach(NSUUID *udid, NSString *label, NSString *developerDir) {
    require(dlopen("/Library/Developer/PrivateFrameworks/CoreSimulator.framework/CoreSimulator", RTLD_NOW) != NULL,
            "CoreSimulator missing");
    NSError *error = nil;
    id context = [NSClassFromString(@"SimServiceContext") sharedServiceContextForDeveloperDir:developerDir error:&error];
    id devices = [context defaultDeviceSetWithError:&error];
    id device = [devices devicesByUDID][udid];
    require([label hasPrefix:@"ReVenera-Keyboard-"] && [[device name] isEqual:label],
            "expected the disposable iPad created for this run");

    // Look up the service in that simulated device only. No host keyboard events.
    mach_port_t port = [device lookup:@"com.apple.coredevice.feature.remote.universalhidservice" error:&error];
    xpc_endpoint_t (*endpoint)(mach_port_t, uint64_t, uint64_t) = dlsym(RTLD_DEFAULT, "xpc_endpoint_create_mach_port_4sim");
    void (*enable)(xpc_connection_t) = dlsym(RTLD_DEFAULT, "xpc_connection_enable_sim2host_4sim");
    require(port && endpoint && enable, "Xcode 27 simulator keyboard service unavailable");
    xpc_endpoint_t target = endpoint(port, 0, 0);
    require(target != nil, "missing simulator endpoint");
    xpc_connection_t connection = xpc_connection_create_from_endpoint(target);
    require(connection != nil, "could not connect to simulator");
    enable(connection);
    xpc_connection_set_event_handler(connection, ^(xpc_object_t event) {
        if (xpc_get_type(event) == XPC_TYPE_ERROR && event != XPC_ERROR_CONNECTION_INVALID) {
            require(NO, "simulator connection interrupted");
        }
    });
    xpc_connection_resume(connection);
    NSDictionary *properties = @{
        @"_ServiceID": @{@"uint": @513},
        @"Product": @{@"string": @"ReVenera test keyboard"},
        @"Transport": @{@"string": @"CoreDevice"},
        @"DeviceTypeHint": @{@"string": @"Keyboard"},
        @"PrimaryUsagePage": @{@"int": @1},
        @"PrimaryUsage": @{@"int": @6},
        @"DeviceUsagePairs": @{@"array": @[@{@"dictionary": @{
            @"DeviceUsagePage": @{@"int": @1}, @"DeviceUsage": @{@"int": @6}
        }}]}
    };
    xpc_object_t create = request(@"createService", @{@"_0": @{@"_CoreDevice_codablePropertyStorage": properties}});
    dispatch_semaphore_t ready = dispatch_semaphore_create(0);
    xpc_connection_send_message_with_reply(connection, create, dispatch_get_global_queue(QOS_CLASS_DEFAULT, 0),
        ^(xpc_object_t reply) {
            require(xpc_get_type(reply) == XPC_TYPE_DICTIONARY && xpc_dictionary_get_uint64(reply, "serviceID") == 513,
                    "could not attach a hardware keyboard");
            dispatch_semaphore_signal(ready);
        });
    require(!dispatch_semaphore_wait(ready, dispatch_time(DISPATCH_TIME_NOW, 8 * NSEC_PER_SEC)), "attach timed out");
    usleep(450000);
    return connection;
}

// Report 1 has a 232-bit USB keyboard usage bitmap, including left Shift (225).
static void report(xpc_connection_t connection, uint8_t usage, BOOL shift) {
    uint8_t state[31] = {1};
    if (usage) state[1 + usage / 8] |= 1 << (usage % 8);
    if (shift) state[29] |= 2;
    NSData *data = [NSData dataWithBytes:state length:sizeof state];
    xpc_connection_send_message(connection, request(@"send", @{@"_0": data, @"_1": @513}));
}

int main(int argc, char **argv) {
    @autoreleasepool {
        require(argc == 4, "run apple/test-ios.sh keyboard");
        NSUUID *udid = [[NSUUID alloc] initWithUUIDString:@(argv[1])];
        require(udid != nil, "missing simulator UUID");
        NSDictionary *keys = @{@"Esc": @41, @"Tab": @43, @"BackTab": @43, @"Down": @81,
                               @"Up": @82, @"Left": @80, @"Right": @79, @"Space": @44};
        xpc_connection_t connection = nil;
        const char *marker = "C2-SEND ";
        char *line = NULL;
        size_t length = 0;
        while (getline(&line, &length, stdin) >= 0) {
            fputs(line, stdout);
            fflush(stdout);
            if (strncmp(line, marker, strlen(marker))) continue;
            @autoreleasepool {
                NSString *key = [@(line + strlen(marker)) stringByTrimmingCharactersInSet:
                                  NSCharacterSet.whitespaceAndNewlineCharacterSet];
                if (!connection) connection = attach(udid, @(argv[2]), @(argv[3]));
                if ([key isEqual:@"Attach"]) continue;
                require(keys[key] != nil, "unexpected test key");
                BOOL shift = [key isEqual:@"BackTab"];
                if (shift) {
                    report(connection, 0, YES);
                    usleep(40000);
                }
                report(connection, [keys[key] intValue], shift);
                usleep(85000);
                report(connection, 0, shift);
                if (shift) {
                    usleep(40000);
                    report(connection, 0, NO);
                }
                usleep(100000);
            }
        }
        free(line);
        require(connection != nil, "no keyboard test requests received");
        xpc_connection_cancel(connection);
    }
}
