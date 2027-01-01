#!/system/bin/sh

stomo_msg() {
    case "${STOMO_LANG:-en}" in
        pt*) printf '%s\n' "$1" ;;
        es*) printf '%s\n' "$3" ;;
        *)   printf '%s\n' "$2" ;;
    esac
}

BASE_DIR="${STOMO_WORK_DIR:-$1}"
if [ -z "$BASE_DIR" ] || [ ! -d "$BASE_DIR" ]; then
    stomo_msg "[ERRO] Diretorio de trabalho invalido: '$BASE_DIR'" "[ERROR] Invalid work directory: '$BASE_DIR'" "[ERROR] Directorio de trabajo invalido: '$BASE_DIR'"
    exit 1
fi

DEFAULT_ITEMS="
enable-disable-com.android.dialer.xml
LatinImeGoogle
GoogleDialer
Qira
quantum
QuantumCore
tiktok
ThermalService
Maps
EtalaseAppsMarvel
KompasdotcomMarvel
VisionPlusMarvel
EtalaseAppsFogos
KompasdotcomFogos
ThemePeachFogos
VisionPlusFogos
TaboolaMipEMEA
PAKS
PaksNotification
Fota
YTMusicSetupWizard
3c_main
AppCloudOobeDTAG
AppCloudOobeMotorola
LenovoId
EtalaseAppsCybert
KompasdotcomCybert
VisionPlusCybert
RaiNews
MobileFeliCaClient
MobileFeliCaMenuMainApp
MobileFeliCaSettingApp
MobileFeliCaWebPluginBoot
EtalaseAppsScout
GoogleHome
GoogleNews
GoogleWallet
KompasdotcomScout
TaboolaMipEMEA2025
VisionPlusScout
datastatusnotification
remoteSimLockAuthentication
remotesimlockservice
uimgbaservice
ActionCore
MotoMagicWordsStub
DciStatsService
SlpcSystem
AiCore
coreservice
CreateWithAI
GoogleAssistant
InmobiInstaller
LiveTranslationStub
MotoJournal
MotoSmartMode
MotoStylus
udc
UXCore
aicore
AndroidDevicePolicy
GoogleOne
vm-system
preinstall
AudioRecorder
CalendarGoogle
CallRedirectionService
Drive
EtalaseAppsNice
expressweatherStub
facebook-appmanager
Gemini
Gmail2
inmobiStub
KompasdotcomNice
Meet
Photos
PlayAutoInstallConfig
PlayAutoInstallExt
SwitchAccess
TaboolaMip
talkback
Videos
VisionPlusNice
YouTube
YTMusic
FontExo2RegularSource
FontRobotoSlabRegular
FontRookeryRegular
FontSpaceGroteskSource
FontWorkSansSource
IconShapePebble
IconShapeRound
IconShapeRoundedRect
IconShapeTeardrop
AiServices
AmazonAppManager
AMXGlobalContainer
AndroidDeveloperVerifier
AppAssistantEnabler
AppCloudHutchison
AppCloudOobeMotorolaStub
BRApps2
ClaroContenedorStub
ClaroIgnite
EasyPrefix
facebook-installer
facebook-services
FamilyLinkParentalControls
GlanceMotorola
GlanceSpacesMotorola
GuideMe
IndusAppStore
MotoFeedbackAssistant
MotoHelp
MotoIotService
MotoOm
MotorolaIgnite
MotoSpaces
OrangeManualSelector
OrangeUpdates
PayJoyAccess
SmartFeed
SYSdll
TelcelContainer
VodafoneAppBox
Wellbeing
BasicDreams
Stk
Stk2
3c_devicemanagement-binary
3c_notification
3c_ota
Bug2GoStub
ChromeHomePageProvider
DemoMode
EnterpriseAdapterService
GoogleFeedback
ModemStatsService
MotoCare
motoDigitalAccount
MotoInstaller
MotoThinkUEM
MyKey
PAKSFinance
PaksFinanceNotification
com.amazon.mShop.android.shopping
LiveTranscribe
Tycho
AdaptClient
AppSelector
AttDeviceHelp
AttDM
AttMobileKey
AttPersonalCloud
AttSUWSimExtns
AttVisualVoicemail
AuraOobeAtt
clitimer
ComcastSettingsExt
Contacts
ContentManager
DepthEffectWallpaperFull
DeviceUnlock
Dialer
EchoLocate
EntitlementAPL
GooglePlayProtectServices
MetroMinusOne
MetroZone
MobileServices
MotoLiveWallpaper3Prebuilt-blue_ryhme_cli
MotoLiveWallpaper3Prebuilt-curious_jellyfish
MotoLiveWallpaper3Prebuilt-delightful_pufferfish
MotoLiveWallpaper3Prebuilt-drifting_turtle
MotoLiveWallpaper3Prebuilt-green_light_cli
MotoLiveWallpaper3Prebuilt-pure_blush_cli
MVS-Lite
RetroRazr
RSU-ADAPTER
RSU-SERVER
SB-XCAP
SpectrumCM
SprintSetupExt
TMO_RSU_2
TmoMinusOne
TmoSettingsExt
TmoSetupExt
TrafficStatsProvider
"

ITEMS_TO_DELETE="${CUSTOM_DEBLOAT_LIST:-$DEFAULT_ITEMS}"
REMOVE_CARRIER="${OPT_DEBLOAT_CARRIER:-1}"

stomo_msg "Iniciando Debloat em $BASE_DIR" "Starting Debloat in $BASE_DIR" "Iniciando Debloat en $BASE_DIR"

if [ "$REMOVE_CARRIER" = "1" ]; then
    find "$BASE_DIR" -type d -path "*/product/carrier" 2>/dev/null | while read -r path; do
        rm -rf "$path"
        stomo_msg "[EXCLUIDO] $path" "[DELETED] $path" "[ELIMINADO] $path"
    done
fi

for item in $ITEMS_TO_DELETE; do
    case "$item" in \#*) continue ;; esac
    find "$BASE_DIR" -name "$item" 2>/dev/null | while read -r path; do
        rm -rf "$path"
        stomo_msg "[EXCLUIDO] $path" "[DELETED] $path" "[ELIMINADO] $path"
    done
done

stomo_msg "Debloat concluido!" "Debloat complete!" "Debloat completado!"
