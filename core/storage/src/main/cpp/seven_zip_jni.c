#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <limits.h>
#include <pthread.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/statvfs.h>
#include <unistd.h>

#include "7z.h"
#include "7zCrc.h"
#include "Delta.h"
#include "Lzma2Dec.h"

_Static_assert(sizeof(void *) == 8 && sizeof(off_t) == 8, "64-bit archives only");
#define JNI_METHOD(name) Java_com_github_gwx90_revenera_core_storage_SevenZipNative_##name
#define MIB (1024u * 1024u)
enum { MAX_FILES = 65536, MAX_NAME_UNITS = 4096, MAX_ENTRY = 64 * MIB };

enum { CHUNK = 256 * 1024, MAX_MEMBER = 256 * MIB, MAX_SPOOL = 1024 * MIB };

static pthread_once_t crc_once = PTHREAD_ONCE_INIT;

// Both SDK allocators charge the same budget, including compressed headers and PPMd dictionaries.
typedef struct {
    ISzAlloc api;
    size_t remaining;
} Budget;

typedef union {
    max_align_t alignment;
    size_t bytes;
} Allocation;

static void *allocate(ISzAllocPtr api, size_t size) {
    Budget *budget = (Budget *)api;
    if (!size || size > budget->remaining || sizeof(Allocation) > budget->remaining - size)
        return NULL;
    Allocation *p = malloc(sizeof(*p) + size);
    if (!p) return NULL;
    p->bytes = sizeof(*p) + size;
    budget->remaining -= p->bytes;
    return p + 1;
}

static void release(ISzAllocPtr api, void *memory) {
    if (!memory) return;
    Allocation *p = (Allocation *)memory - 1;
    ((Budget *)api)->remaining += p->bytes;
    free(p);
}

typedef struct {
    ILookInStream stream;
    const Byte *data;
    size_t length, position;
    Budget budget;
    CSzArEx db;
    UInt32 block;
    Byte *buffer;
    size_t capacity;
    int spool; // unlinked file for one verified large solid block, or -1
} Archive;

// The decoder consumes compressed input directly from the mapping via Look/Skip.
// Only SDK Read requests (e.g. archive headers) need a copy.
static SRes look(ILookInStreamPtr stream, const void **data, size_t *size) {
    const Archive *a = (const Archive *)stream;
    if (*size > a->length - a->position) *size = a->length - a->position;
    *data = a->data + a->position;
    return SZ_OK;
}

static SRes skip(ILookInStreamPtr stream, size_t size) {
    Archive *a = (Archive *)stream;
    if (size > a->length - a->position) return SZ_ERROR_INPUT_EOF;
    a->position += size;
    return SZ_OK;
}

static SRes read_bytes(ILookInStreamPtr stream, void *buffer, size_t *size) {
    const void *data;
    look(stream, &data, size);
    if (*size) memcpy(buffer, data, *size);
    return skip(stream, *size);
}

static SRes seek(ILookInStreamPtr stream, Int64 *offset, ESzSeek origin) {
    Archive *a = (Archive *)stream;
    Int64 base = origin == SZ_SEEK_CUR ? a->position : origin == SZ_SEEK_END ? a->length : 0;
    if (*offset < -base || *offset > (Int64)a->length - base) return SZ_ERROR_READ;
    *offset += base;
    a->position = (size_t)*offset;
    return SZ_OK;
}

static void clear_block(Archive *a) {
    if (a->spool >= 0) close(a->spool);
    a->spool = -1;
    release(&a->budget.api, a->buffer);
    a->buffer = NULL;
    a->capacity = 0;
}

static void destroy(Archive *a) {
    clear_block(a);
    SzArEx_Free(&a->db, &a->budget.api);
    munmap((void *)a->data, a->length);
    free(a);
}

static void fail(JNIEnv *env, const char *message) {
    jclass exception = (*env)->FindClass(env, "java/io/IOException");
    if (exception) (*env)->ThrowNew(env, exception, message);
}

static void decoder_error(JNIEnv *env, SRes code) {
    if ((*env)->ExceptionCheck(env)) return;
    char message[96];
    snprintf(message, sizeof(message), "7z %s (SDK error %d)",
             code == SZ_ERROR_MEM ? "memory limit exceeded" :
             code == SZ_ERROR_WRITE ? "temporary storage write failed" :
             code == SZ_ERROR_CRC ? "CRC mismatch" :
             code == SZ_ERROR_UNSUPPORTED ? "unsupported method or encryption" :
             "invalid or corrupt archive", code);
    fail(env, message);
}

static int path_bytes(JNIEnv *env, jbyteArray path, char *name) {
    jsize n = (*env)->GetArrayLength(env, path);
    if (n > 0 && n < PATH_MAX) {
        (*env)->GetByteArrayRegion(env, path, 0, n, (jbyte *)name);
        if ((*env)->ExceptionCheck(env)) return 0;
        name[n] = 0;
        if (!memchr(name, 0, n)) return 1;
    }
    fail(env, "Invalid 7z path");
    return 0;
}

JNIEXPORT jlong JNICALL JNI_METHOD(open)(JNIEnv *env, jobject self, jbyteArray path) {
    char name[PATH_MAX];
    if (!path_bytes(env, path, name)) return 0;
    int fd = open(name, O_RDONLY | O_CLOEXEC | O_NONBLOCK);
    struct stat st;
    if (fd < 0 || fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_size < k7zStartHeaderSize) {
        if (fd >= 0) close(fd);
        fail(env, "Expected a readable regular 7z file with a complete start header");
        return 0;
    }
    void *map = mmap(NULL, st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (map == MAP_FAILED) {
        fail(env, "Cannot map 7z file");
        return 0;
    }
    Archive *a = calloc(1, sizeof(*a));
    if (!a) {
        munmap(map, st.st_size);
        fail(env, "Cannot allocate 7z state");
        return 0;
    }
    a->spool = -1;
    a->data = map;
    a->length = st.st_size;
    a->stream = (ILookInStream){look, skip, read_bytes, seek};
    a->budget = (Budget){{allocate, release}, 32 * MIB};
    pthread_once(&crc_once, CrcGenerateTable);
    SzArEx_Init(&a->db);
    SRes result = SzArEx_Open(&a->db, &a->stream, &a->budget.api, &a->budget.api);
    if (result != SZ_OK || a->db.NumFiles > MAX_FILES) {
        destroy(a);
        if (result != SZ_OK) decoder_error(env, result);
        else fail(env, "Too many 7z entries");
        return 0;
    }
    // Raise the total live SDK allocation limit from 32 MiB to 256 MiB for solid blocks.
    a->budget.remaining += (256 - 32) * MIB;
    return (jlong)(intptr_t)a;
}

JNIEXPORT jint JNICALL JNI_METHOD(count)(JNIEnv *env, jobject self, jlong handle) {
    return (jint)((Archive *)(intptr_t)handle)->db.NumFiles;
}

JNIEXPORT jstring JNICALL JNI_METHOD(name)(JNIEnv *env, jobject self, jlong handle, jint index) {
    const CSzArEx *db = &((Archive *)(intptr_t)handle)->db;
    if ((UInt32)index >= db->NumFiles) {
        fail(env, "Invalid 7z index");
        return NULL;
    }
    size_t length = SzArEx_GetFileNameUtf16(db, index, NULL);
    if (length < 2 || length > MAX_NAME_UNITS + 1) {
        fail(env, "Invalid 7z entry name length");
        return NULL;
    }
    UInt16 name[MAX_NAME_UNITS + 1];
    SzArEx_GetFileNameUtf16(db, index, name);
    return (*env)->NewString(env, (const jchar *)name, (jsize)length - 1);
}

JNIEXPORT jlong JNICALL JNI_METHOD(size)(JNIEnv *env, jobject self, jlong handle, jint index) {
    const CSzArEx *db = &((Archive *)(intptr_t)handle)->db;
    if ((UInt32)index >= db->NumFiles || SzArEx_GetFileSize(db, index) > INT64_MAX) {
        fail(env, "Invalid 7z entry size");
        return 0;
    }
    return SzArEx_IsDir(db, index) ? -1 : (jlong)SzArEx_GetFileSize(db, index);
}

typedef struct {
    JNIEnv *env;
    jobject callback;
    jmethodID run;
} Checkpoint;

static SRes check_cancel(const Checkpoint *check) {
    JNIEnv *env = check->env;
    (*env)->CallVoidMethod(env, check->callback, check->run);
    return (*env)->ExceptionCheck(env) ? SZ_ERROR_PROGRESS : SZ_OK;
}

static SRes write_chunk(int fd, const Byte *data, size_t size, off_t pos) {
    for (size_t sent = 0; sent < size;) {
        ssize_t n = pwrite(fd, data + sent, size - sent, pos + sent);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return SZ_ERROR_WRITE;
        sent += n;
    }
    return SZ_OK;
}

// The previous output is the LZMA history. Map it privately so only the current
// chunk incurs copy-on-write. Unmap before checked writes: no dirty shared pages
// (and thus no SIGBUS from allocating disk space through a shared mapping).
static SRes decode_to_spool(Archive *a, const Checkpoint *check, CLzma2Dec *lz,
                            int lzma2, const Byte *input, size_t packed, size_t total) {
    if (ftruncate(a->spool, total)) return SZ_ERROR_WRITE;
    CLzmaDec *d = &lz->decoder;
    const size_t history = d->prop.dicSize;
    for (size_t pos = 0; pos < total;) {
        RINOK(check_cancel(check))
        size_t n = total - pos < CHUNK ? total - pos : CHUNK;
        // CHUNK is a multiple of both 4 KiB and 16 KiB. Keep every legal distance.
        size_t base = pos > history ? (pos - history) / CHUNK * CHUNK : 0;
        d->dicPos = pos - base;
        d->dicBufSize = d->dicPos + n;
        d->dic = mmap(NULL, d->dicBufSize, PROT_READ | PROT_WRITE, MAP_PRIVATE, a->spool, base);
        if (d->dic == MAP_FAILED) return SZ_ERROR_MEM;
        size_t consumed = packed;
        ELzmaStatus status;
        ELzmaFinishMode mode = pos + n == total ? LZMA_FINISH_END : LZMA_FINISH_ANY;
        SRes result = lzma2
            ? Lzma2Dec_DecodeToDic(lz, d->dicBufSize, input, &consumed, mode, &status)
            : LzmaDec_DecodeToDic(d, d->dicBufSize, input, &consumed, mode, &status);
        if (result == SZ_OK && d->dicPos == d->dicBufSize && consumed <= packed)
            memcpy(a->buffer, d->dic + (pos - base), n);
        else result = SZ_ERROR_DATA;
        munmap(d->dic, d->dicBufSize);
        d->dic = NULL;
        if (result != SZ_OK) return result;
        input += consumed;
        packed -= consumed;
        if (mode == LZMA_FINISH_END && status != LZMA_STATUS_FINISHED_WITH_MARK &&
            (lzma2 || status != LZMA_STATUS_MAYBE_FINISHED_WITHOUT_MARK)) return SZ_ERROR_DATA;
        RINOK(write_chunk(a->spool, a->buffer, n, pos))
        pos += n;
    }
    return packed == 0 ? SZ_OK : SZ_ERROR_DATA;
}

static SRes stream_folder(Archive *a, const Checkpoint *check, CLzma2Dec *lz) {
    const CSzArEx *db = &a->db;
    const CSzAr *ar = &db->db;
    const UInt32 block = a->block;
    const Byte *data = ar->CodersData + ar->FoCodersOffsets[block];
    CSzData sd = {data, ar->FoCodersOffsets[block + 1] - ar->FoCodersOffsets[block]};
    CSzFolder folder;
    RINOK(SzGetNextFolderItem(&folder, &sd))
    if (sd.Size || (folder.NumCoders != 1 && folder.NumCoders != 2) ||
        folder.NumPackStreams != 1 || folder.PackStreams[0] != 0 ||
        folder.Coders[0].NumStreams != 1 || folder.NumBonds != folder.NumCoders - 1 ||
        folder.UnpackStream != folder.NumCoders - 1 ||
        ar->FoToMainUnpackSizeIndex[block] != folder.UnpackStream)
        return SZ_ERROR_UNSUPPORTED;
    const size_t total = SzAr_GetFolderUnpackSize(ar, block);
    unsigned delta = 0;
    if (folder.NumCoders == 2) {
        const CSzCoderInfo *filter = &folder.Coders[1];
        if (filter->MethodID != 3 || filter->NumStreams != 1 || filter->PropsSize != 1 ||
            folder.Bonds[0].InIndex != 1 || folder.Bonds[0].OutIndex != 0)
            return SZ_ERROR_UNSUPPORTED;
        if (ar->CoderUnpackSizes[ar->FoToCoderUnpackSizes[block]] != total) return SZ_ERROR_ARCHIVE;
        delta = 1u + data[filter->PropsOffset];
    }

    const CSzCoderInfo *coder = &folder.Coders[0];
    const Byte *props = data + coder->PropsOffset;
    const int lzma2 = coder->MethodID == 0x21;
    if (lzma2 && coder->PropsSize == 1) {
        RINOK(Lzma2Dec_AllocateProbs(lz, props[0], &a->budget.api))
        Lzma2Dec_Init(lz);
    } else if (coder->MethodID == 0x30101 && coder->PropsSize == 5) {
        RINOK(LzmaDec_AllocateProbs(&lz->decoder, props, 5, &a->budget.api))
        LzmaDec_Init(&lz->decoder);
    } else return SZ_ERROR_UNSUPPORTED;

    UInt32 pack = ar->FoStartPackStreamIndex[block];
    if (pack >= ar->NumPackStreams || db->dataPos > a->length) return SZ_ERROR_ARCHIVE;
    UInt64 pos = ar->PackPositions[pack], end = ar->PackPositions[pack + 1];
    if (pos > end || end > a->length - db->dataPos) return SZ_ERROR_ARCHIVE;
    RINOK(decode_to_spool(a, check, lz, lzma2, a->data + db->dataPos + pos, end - pos, total))

    // Finish all dictionary references before applying the filter in place.
    // Delta history continues across both chunks and member boundaries.
    Byte state[DELTA_STATE_SIZE];
    if (delta) Delta_Init(state);
    UInt32 folder_crc = CRC_INIT_VAL;
    size_t offset = 0;
    for (UInt32 i = db->FolderToFile[block]; i < db->FolderToFile[block + 1]; i++) {
        UInt64 remaining = SzArEx_GetFileSize(db, i);
        if (remaining > total - offset) return SZ_ERROR_ARCHIVE;
        UInt32 crc = CRC_INIT_VAL;
        while (remaining) {
            RINOK(check_cancel(check))
            size_t n = remaining < CHUNK ? remaining : CHUNK;
            if (pread(a->spool, a->buffer, n, offset) != (ssize_t)n) return SZ_ERROR_READ;
            if (delta) {
                Delta_Decode(state, delta, a->buffer, n);
                RINOK(write_chunk(a->spool, a->buffer, n, offset))
            }
            crc = CrcUpdate(crc, a->buffer, n);
            if (SzBitWithVals_Check(&ar->FolderCRCs, block))
                folder_crc = CrcUpdate(folder_crc, a->buffer, n);
            offset += n;
            remaining -= n;
        }
        if (SzBitWithVals_Check(&db->CRCs, i) && CRC_GET_DIGEST(crc) != db->CRCs.Vals[i])
            return SZ_ERROR_CRC;
    }
    if (offset != total) return SZ_ERROR_DATA;
    if (SzBitWithVals_Check(&ar->FolderCRCs, block) &&
        CRC_GET_DIGEST(folder_crc) != ar->FolderCRCs.Vals[block]) return SZ_ERROR_CRC;
    return SZ_OK;
}

static SRes spill(Archive *a, const Checkpoint *check, jbyteArray scratch) {
    const CSzArEx *db = &a->db;
    const UInt32 block = a->block;
    UInt64 bytes = SzAr_GetFolderUnpackSize(&db->db, block);
    if (bytes > MAX_SPOOL) {
        fail(check->env, "7z solid block exceeds temporary storage quota");
        return SZ_ERROR_WRITE;
    }
    // Do not let a tiny metadata request expand an otherwise inadmissible member.
    for (UInt32 i = db->FolderToFile[block]; i < db->FolderToFile[block + 1]; i++)
        if (SzArEx_GetFileSize(db, i) > MAX_MEMBER) return SZ_ERROR_MEM;

    char name[PATH_MAX];
    if (!path_bytes(check->env, scratch, name)) return SZ_ERROR_WRITE;
    a->spool = mkstemp(name);
    if (a->spool < 0 || unlink(name) != 0 || fcntl(a->spool, F_SETFD, FD_CLOEXEC) < 0)
        return SZ_ERROR_WRITE;
    struct statvfs fs;
    if (fstatvfs(a->spool, &fs) || !fs.f_frsize || fs.f_bavail < (bytes + fs.f_frsize - 1) / fs.f_frsize)
        return SZ_ERROR_WRITE;
    a->buffer = allocate(&a->budget.api, CHUNK);
    // Charge the single dirty private window as well as the checked I/O buffer.
    if (!a->buffer || a->budget.remaining < CHUNK) return SZ_ERROR_MEM;
    a->budget.remaining -= CHUNK;
    CLzma2Dec decoder;
    Lzma2Dec_CONSTRUCT(&decoder)
    SRes result = stream_folder(a, check, &decoder);
    Lzma2Dec_FreeProbs(&decoder, &a->budget.api);
    a->budget.remaining += CHUNK;
    if (result == SZ_OK && fsync(a->spool)) result = SZ_ERROR_WRITE;
    return result;
}

// Keep the SDK fast path for normal folders. The spill cache and the in-memory
// folder are mutually exclusive, and neither is reused after a failed decode.
static SRes prepare(Archive *a, const Checkpoint *check, UInt32 index, jbyteArray scratch, size_t *offset) {
    const CSzArEx *db = &a->db;
    UInt32 block = db->FileToFolder[index];
    if (a->spool >= 0 && a->block != block) clear_block(a);
    if (a->spool < 0) {
        size_t size;
        SRes result = SzArEx_Extract(db, &a->stream, index, &a->block, &a->buffer,
                                    &a->capacity, offset, &size, &a->budget.api, &a->budget.api);
        if (result == SZ_OK)
            return size == SzArEx_GetFileSize(db, index) && *offset <= a->capacity &&
                size <= a->capacity - *offset ? SZ_OK : SZ_ERROR_DATA;
        if (result != SZ_ERROR_MEM || block >= db->db.NumFolders) return result;
        clear_block(a);
        RINOK(spill(a, check, scratch))
    }
    *offset = db->UnpackPositions[index] - db->UnpackPositions[db->FolderToFile[block]];
    UInt64 total = SzAr_GetFolderUnpackSize(&db->db, block);
    return *offset <= total && SzArEx_GetFileSize(db, index) <= total - *offset ? SZ_OK : SZ_ERROR_DATA;
}

JNIEXPORT jbyteArray JNICALL JNI_METHOD(read)(JNIEnv *env, jobject self, jlong handle, jint index,
                                             jbyteArray scratch, jobject callback, jobject output) {
    Archive *a = (Archive *)(intptr_t)handle;
    if ((UInt32)index >= a->db.NumFiles || SzArEx_IsDir(&a->db, index)) {
        fail(env, "Invalid 7z file index");
        return NULL;
    }
    UInt64 size = SzArEx_GetFileSize(&a->db, index);
    if (size > (output ? MAX_MEMBER : MAX_ENTRY)) {
        fail(env, output ? "7z entry exceeds export quota" : "7z entry exceeds 64 MiB");
        return NULL;
    }
    jclass type = (*env)->GetObjectClass(env, callback);
    if (!type) return NULL;
    Checkpoint check = {env, callback, (*env)->GetMethodID(env, type, "run", "()V")};
    if (!check.run) return NULL;
    size_t offset;
    SRes result = prepare(a, &check, index, scratch, &offset);
    if (result != SZ_OK) {
        clear_block(a);
        decoder_error(env, result);
        return NULL;
    }

    jmethodID write_bytes = NULL;
    if (output) {
        type = (*env)->GetObjectClass(env, output);
        if (!type) return NULL;
        write_bytes = (*env)->GetMethodID(env, type, "write", "([BII)V");
        if (!write_bytes) return NULL;
    }
    jbyteArray bytes = (*env)->NewByteArray(env, (jsize)(output && size > CHUNK ? CHUNK : size));
    if (!bytes) return NULL;
    for (size_t pos = 0; pos < size;) {
        if (check_cancel(&check) != SZ_OK) return NULL;
        size_t n = size - pos;
        if (n > CHUNK) n = CHUNK;
        const Byte *src = a->buffer;
        if (a->spool < 0) src += offset + pos;
        else if (pread(a->spool, a->buffer, n, offset + pos) != (ssize_t)n) {
            clear_block(a);
            fail(env, "Cannot read 7z temporary storage");
            return NULL;
        }
        (*env)->SetByteArrayRegion(env, bytes, output ? 0 : (jsize)pos, (jsize)n, (const jbyte *)src);
        if ((*env)->ExceptionCheck(env)) return NULL;
        if (output) {
            (*env)->CallVoidMethod(env, output, write_bytes, bytes, 0, (jint)n);
            if ((*env)->ExceptionCheck(env)) return NULL;
        }
        pos += n;
    }
    return output ? NULL : bytes;
}

JNIEXPORT void JNICALL JNI_METHOD(close)(JNIEnv *env, jobject self, jlong handle) {
    destroy((Archive *)(intptr_t)handle);
}
