; MCJE Launcher Installer Script for Inno Setup
; This script creates a Windows installer that:
; 1. Bundles Java 21 (Adoptium Temurin JRE)
; 2. Installs the launcher bootstrap
; 3. Creates Start Menu and Desktop shortcuts

#define MyAppName "MCJE Launcher"
#define MyAppVersion "1.1.0"
; Stops the build, instead of making a setup whose program finds no Java
#if !FileExists(AddBackslash(SourcePath) + "jre\bin\javaw.exe") || !FileExists(AddBackslash(SourcePath) + "jre\bin\java.exe")
  #error The bundled Java is not complete: jre\bin\javaw.exe and jre\bin\java.exe must exist. Run build-installer.ps1.
#endif
#define MyAppPublisher "MCJE"
#define MyAppURL "https://mcje-bucket.sfo3.digitaloceanspaces.com/"
#define MyAppExeName "MCJE Launcher.exe"

[Setup]
; Application metadata
AppId={{A1B2C3D4-E5F6-7890-ABCD-EF1234567890}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppPublisher={#MyAppPublisher}
AppPublisherURL={#MyAppURL}
AppSupportURL={#MyAppURL}
AppUpdatesURL={#MyAppURL}

; Installation settings
DefaultDirName={autopf}\{#MyAppName}
DefaultGroupName={#MyAppName}
DisableProgramGroupPage=yes
; LicenseFile=..\..\LICENSE.txt  ; Uncomment to show license during install
OutputDir=..\..\dist\windows
OutputBaseFilename=MCJE-Launcher-Setup
SetupIconFile=resources\icon.ico
; For a quick test without icon, comment out SetupIconFile above
Compression=lzma2/ultra64
SolidCompression=yes
WizardStyle=modern

; Privilege settings - install for current user by default
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog

; The check in PrepareToInstall asks the player instead: closing by force could end a running game
CloseApplications=no

; Uninstaller
UninstallDisplayIcon={app}\resources\icon.ico
UninstallDisplayName={#MyAppName}

; Architecture
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "Create a desktop shortcut"

[InstallDelete]
; Setup 1.0.0 put the files of jre\bin directly into jre. Only this folder, it holds nothing of the player
Type: filesandordirs; Name: "{app}\jre"

[Files]
; Java 21 Runtime (bundled)
Source: "jre\*"; DestDir: "{app}\jre"; Flags: ignoreversion recursesubdirs createallsubdirs

; Launcher Bootstrap JAR (copied by build script to fixed name)
Source: "launcher-bootstrap.jar"; DestDir: "{app}"; Flags: ignoreversion

; Launcher executable wrapper
Source: "resources\launcher.exe"; DestDir: "{app}"; DestName: "{#MyAppExeName}"; Flags: ignoreversion

; Icon and resources
Source: "resources\icon.ico"; DestDir: "{app}\resources"; Flags: ignoreversion

[Icons]
; Start Menu shortcut
Name: "{autoprograms}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"; IconFilename: "{app}\resources\icon.ico"; Comment: "Launch MCJE Minecraft Launcher"

; Desktop shortcut (if selected)
Name: "{autodesktop}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"; IconFilename: "{app}\resources\icon.ico"; Tasks: desktopicon; Comment: "Launch MCJE Minecraft Launcher"

[Run]
; Option to run after install
Filename: "{app}\{#MyAppExeName}"; Description: "{cm:LaunchProgram,{#StringChange(MyAppName, '&', '&&')}}"; Flags: nowait postinstall skipifsilent

[Registry]
; Register application for Add/Remove Programs
Root: HKCU; Subkey: "Software\{#MyAppPublisher}\{#MyAppName}"; ValueType: string; ValueName: "InstallPath"; ValueData: "{app}"; Flags: uninsdeletekey
Root: HKCU; Subkey: "Software\{#MyAppPublisher}\{#MyAppName}"; ValueType: string; ValueName: "Version"; ValueData: "{#MyAppVersion}"

[UninstallDelete]
; Clean up launcher data directory on uninstall (optional - commented out to preserve user data)
; Type: filesandordirs; Name: "{userappdata}\..\Documents\MCJE"

[Code]
// Custom code for installation logic
var
  DownloadPage: TDownloadWizardPage;

function OnDownloadProgress(const Url, FileName: String; const Progress, ProgressMax: Int64): Boolean;
begin
  if Progress = ProgressMax then
    Log(Format('Successfully downloaded file to {tmp}: %s', [FileName]));
  Result := True;
end;

procedure InitializeWizard;
begin
  DownloadPage := CreateDownloadPage(SetupMessage(msgWizardPreparing), SetupMessage(msgPreparingDesc), @OnDownloadProgress);
end;

function NextButtonClick(CurPageID: Integer): Boolean;
begin
  Result := True;
end;

// A running launcher keeps its jar open, a running game keeps the bundled Java open.
function IsInUse(const FileName: String): Boolean;
var
  Stream: TFileStream;
  I: Integer;
begin
  Result := False;
  if not FileExists(FileName) then
    Exit;
  // Virus scanners open files for a moment, so one refusal is not enough
  for I := 1 to 4 do
  begin
    try
      Stream := TFileStream.Create(FileName, fmOpenRead or fmShareExclusive);
      Stream.Free;
      Result := False;
      Exit;
    except
      Result := True;
      Sleep(500);
    end;
  end;
end;

// Replacing the Java of a running launcher would leave half of the old and half of the new one
function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  Result := '';
  while IsInUse(ExpandConstant('{app}\launcher-bootstrap.jar')) or IsInUse(ExpandConstant('{app}\jre\lib\modules')) do
  begin
    if SuppressibleMsgBox('The MCJE Launcher or a game started with it is still open. Please close it, then press Retry.',
      mbError, MB_RETRYCANCEL, IDCANCEL) <> IDRETRY then
    begin
      Result := 'The MCJE Launcher or a game started with it is still open. Nothing was changed. Please close it and start the setup again.';
      Exit;
    end;
  end;
end;

// Check if running on 64-bit Windows
function IsX64: Boolean;
begin
  Result := Is64BitInstallMode;
end;

// Custom messages
procedure CurStepChanged(CurStep: TSetupStep);
begin
  if CurStep = ssPostInstall then
  begin
    Log('Installation completed successfully!');
  end;
end;
