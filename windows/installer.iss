#ifndef AppVersion
  #define AppVersion "0.1.0"
#endif
#ifndef Platform
  #define Platform "x64"
#endif
[Setup]
AppName=ReVenera
AppVersion={#AppVersion}
AppPublisher=ReVenera
PrivilegesRequired=lowest
MinVersion=10.0.19041
#if Platform == "ARM64"
ArchitecturesAllowed=arm64
ArchitecturesInstallIn64BitMode=arm64
#else
ArchitecturesAllowed=x64compatible and not arm64
ArchitecturesInstallIn64BitMode=x64compatible
#endif
#ifdef Review
AppId=ReVenera.InstallReview.{#Platform}
DefaultDirName={localappdata}\Programs\ReVenera.InstallReview
#else
AppId=ReVenera.Reader.{#Platform}
DefaultDirName={localappdata}\Programs\ReVenera
#endif
UsePreviousAppDir=yes
DisableProgramGroupPage=yes
UninstallDisplayIcon={app}\ReVenera.exe
SetupIconFile=out\ReVenera.ico
Compression=lzma2/fast
SolidCompression=yes
OutputDir=out
OutputBaseFilename=ReVenera-{#Platform}-{#AppVersion}-Setup
WizardStyle=modern

[Files]
#ifdef Previous
Source: "out\Previous\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs
#else
Source: "out\Release\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs
#endif
[Icons]
#ifndef Review
Name: "{userprograms}\ReVenera"; Filename: "{app}\ReVenera.exe"
#endif
