[Setup]
AppId={{6B0F4C1A-3D7E-4E55-9C0B-8A2F51D7E3A4}
AppName=PhoneSync
AppVersion={#AppVersion}
AppPublisher=PhoneSync
DefaultDirName={autopf}\PhoneSync
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
OutputDir={#Out}
OutputBaseFilename=phonesync-setup-v{#AppVersion}-windows-x64
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
UninstallDisplayName=PhoneSync
UninstallDisplayIcon={app}\phonesync.exe
SetupIconFile=..\icon\icon.ico

[Tasks]
Name: "autostart"; Description: "Start PhoneSync when I sign in to Windows (it stays in the tray)"

[Files]
Source: "{#Exe}"; DestDir: "{app}"; Flags: ignoreversion

[Registry]
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: string; ValueName: "PhoneSync"; ValueData: """{app}\phonesync.exe"" --background"; Flags: uninsdeletevalue; Tasks: autostart

[Icons]
Name: "{autoprograms}\PhoneSync"; Filename: "{app}\phonesync.exe"

[Run]
Filename: "{app}\phonesync.exe"; Description: "Start PhoneSync"; Flags: nowait postinstall skipifsilent
Filename: "{app}\phonesync.exe"; Flags: nowait; Check: Relaunching

[Code]
function Relaunching: Boolean;
begin
  Result := ExpandConstant('{param:RELAUNCH|0}') = '1';
end;

procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
begin
  if (CurUninstallStep = usPostUninstall) and not UninstallSilent then
    if MsgBox('Also delete the pairing key and settings?' + #13#10 +
              'Keep them if you plan to install PhoneSync again, so your phone stays paired.',
              mbConfirmation, MB_YESNO or MB_DEFBUTTON2) = IDYES then
      DelTree(ExpandConstant('{userappdata}\PhoneSync'), True, True, True);
end;
