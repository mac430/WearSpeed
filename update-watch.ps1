# 下載最新版 WearSpeed 並安裝到已連線的 Wear OS 手錶
$ErrorActionPreference = "Stop"
$apk = Join-Path $env:TEMP "WearSpeed.apk"
Write-Host "下載最新版 APK..."
Invoke-WebRequest -Uri "https://github.com/mac430/WearSpeed/releases/download/latest/WearSpeed.apk" -OutFile $apk -UseBasicParsing

# 從已連線裝置中找出手錶（ro.build.characteristics 含 watch）
$serials = adb devices | Select-String "`tdevice$" | ForEach-Object { $_.ToString().Split("`t")[0] }
$watch = $serials | Where-Object { (adb -s $_ shell getprop ro.build.characteristics) -match "watch" } | Select-Object -First 1
if (-not $watch) {
    Write-Host "找不到已連線的手錶。請先在手錶開啟無線偵錯，再執行：adb connect 手錶IP:連接埠" -ForegroundColor Red
    exit 1
}
Write-Host "安裝到手錶 $watch ..."
adb -s $watch install -r $apk
adb -s $watch shell dumpsys package tw.mac430.wearspeed | Select-String "versionName"
