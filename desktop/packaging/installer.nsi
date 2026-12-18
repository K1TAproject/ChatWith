Unicode True
!include "MUI2.nsh"
!define PRODUCT "ChatWith"
!define UNINSTALL "Software\Microsoft\Windows\CurrentVersion\Uninstall\ChatWith"
Name "ChatWith"
OutFile "${OUTPUT}"
InstallDir "$LOCALAPPDATA\Programs\ChatWith"
RequestExecutionLevel user
SetCompressor /SOLID lzma
Icon "ChatWith.ico"
UninstallIcon "ChatWith.ico"
VIProductVersion "${VERSION}.0"
VIAddVersionKey "ProductName" "ChatWith"
VIAddVersionKey "FileDescription" "ChatWith Setup"
VIAddVersionKey "FileVersion" "${VERSION}"
VIAddVersionKey "LegalCopyright" "K1TAproject"
!define MUI_ICON "ChatWith.ico"
!define MUI_UNICON "ChatWith.ico"
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_INSTFILES
!define MUI_FINISHPAGE_RUN "$INSTDIR\ChatWith.exe"
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "SimpChinese"

Section
  SetOutPath "$INSTDIR"
  File /r "${IMAGE}\*"
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  CreateShortCut "$SMPROGRAMS\ChatWith.lnk" "$INSTDIR\ChatWith.exe"
  WriteRegStr HKCU "${UNINSTALL}" "DisplayName" "ChatWith"
  WriteRegStr HKCU "${UNINSTALL}" "DisplayIcon" "$INSTDIR\ChatWith.exe"
  WriteRegStr HKCU "${UNINSTALL}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "${UNINSTALL}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
SectionEnd

Section "Uninstall"
  Delete "$SMPROGRAMS\ChatWith.lnk"
  DeleteRegKey HKCU "${UNINSTALL}"
  !include "${REMOVE_LIST}"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"
SectionEnd
