#!/usr/bin/env bash
set -euo pipefail

# 電視時間管家 - Google TV Wi-Fi ADB 一鍵安裝與權限設定腳本
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJECT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
APK_PATH="${APK_PATH:-$PROJECT_DIR/app/build/outputs/apk/debug/app-debug.apk}"
PKG="com.tvguardian.app"
ADB="${ADB_BIN:-adb}"

if ! command -v "$ADB" >/dev/null 2>&1; then
  if [[ -x "$HOME/Library/Android/sdk/platform-tools/adb" ]]; then
    ADB="$HOME/Library/Android/sdk/platform-tools/adb"
  else
    echo "❌ 找不到 adb，請先安裝 Android Platform Tools（macOS：brew install android-platform-tools）"
    exit 1
  fi
fi

TV_ADDR="${1:-}"
BOT_TOKEN="${2:-}"
PARENT_PIN="${3:-}"
WEEKDAY_MIN="${4:-30}"
WEEKEND_MIN="${5:-60}"
HDMI1_NAME="${HDMI1_NAME:-HDMI 1}"
HDMI2_NAME="${HDMI2_NAME:-HDMI 2}"
HDMI3_NAME="${HDMI3_NAME:-HDMI 3}"

if [[ -z "$TV_ADDR" ]]; then
  echo "用法："
  echo "  $0 <電視IP:連接埠> [TELEGRAM_BOT_TOKEN] [4位數家長PIN碼] [平日分鐘] [假日分鐘]"
  echo ""
  echo "範例："
  echo "  $0 192.168.1.100:5555 \"123456789:AAHxxxxxxx\" 4829 30 60"
  echo ""
  echo "進階自訂 HDMI 裝置名稱（選填環境變數）："
  echo "  HDMI1_NAME=\"第四台\" HDMI2_NAME=\"Apple TV\" HDMI3_NAME=\"Switch\" $0 192.168.1.100:5555 \"TOKEN\" 4829 30 60"
  exit 1
fi

if [[ -z "$PARENT_PIN" || "$PARENT_PIN" == "0000" ]]; then
  PARENT_PIN=$(awk 'BEGIN{srand(); printf "%04d", int(1000 + rand() * 8999)}')
  echo "🔐 未指定安全 PIN 碼（或為預設 0000），已自動產生專屬 4 位數家長 PIN 碼：$PARENT_PIN（請記下！）"
fi

if [[ ! -f "$APK_PATH" ]]; then
  echo "❌ 找不到 APK：$APK_PATH"
  echo "   請先編譯 APK 或透過環境變數 APK_PATH=/path/to/app.apk 指定下載好的 APK。"
  exit 1
fi

echo "=========================================="
echo "📺 電視時間管家 - Google TV 自動安裝工具"
echo "=========================================="
echo "目標電視：$TV_ADDR"
echo ""

echo "1) 連線到 Google TV..."
"$ADB" connect "$TV_ADDR" || true
sleep 1

DEVICE_STATE=$("$ADB" -s "$TV_ADDR" get-state 2>/dev/null || true)
if [[ "$DEVICE_STATE" != "device" ]]; then
  echo ""
  echo "⚠️ 尚未連線或尚未授權！"
  echo "   • Android TV 11~14 無線偵錯請先執行：adb pair <配對IP:埠號> <6位數配對碼>"
  echo "   • 若電視跳出「允許偵錯」視窗，請勾選一律允許並按下確認後再重新執行。"
  exit 1
fi

echo "2) 安裝電視時間管家 APK..."
"$ADB" -s "$TV_ADDR" install -r -g "$APK_PATH"

echo "3) 開啟 Android TV 所需權限（懸浮視窗、使用量、影片讀取、無障礙、HDMI 訊號偵測、省電白名單）..."
"$ADB" -s "$TV_ADDR" shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow
"$ADB" -s "$TV_ADDR" shell appops set "$PKG" GET_USAGE_STATS allow
"$ADB" -s "$TV_ADDR" shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null || true
"$ADB" -s "$TV_ADDR" shell pm grant "$PKG" android.permission.READ_LOGS 2>/dev/null || true
"$ADB" -s "$TV_ADDR" shell cmd notification allow_listener "$PKG/$PKG.service.TvNotificationListener"
"$ADB" -s "$TV_ADDR" shell dumpsys deviceidle whitelist +"$PKG" >/dev/null 2>&1 || true

# 保留原本的無障礙服務，並加入電視時間管家
ACC_COMPONENT="$PKG/$PKG.service.TvAccessibilityService"
EXISTING_ACC=$("$ADB" -s "$TV_ADDR" shell settings get secure enabled_accessibility_services | tr -d '\r')
if [[ -z "$EXISTING_ACC" || "$EXISTING_ACC" == "null" ]]; then
  NEW_ACC="$ACC_COMPONENT"
elif [[ "$EXISTING_ACC" == *"$ACC_COMPONENT"* ]]; then
  NEW_ACC="$EXISTING_ACC"
else
  NEW_ACC="$EXISTING_ACC:$ACC_COMPONENT"
fi
"$ADB" -s "$TV_ADDR" shell settings put secure enabled_accessibility_services "$NEW_ACC"
"$ADB" -s "$TV_ADDR" shell settings put secure accessibility_enabled 1

echo "4) 啟動電視時間管家..."
"$ADB" -s "$TV_ADDR" shell am start -n "$PKG/.ui.MainActivity"
sleep 2

echo "5) 寫入規則設定（平日 ${WEEKDAY_MIN} 分／假日 ${WEEKEND_MIN} 分／PIN ${PARENT_PIN}）..."
if [[ -n "$BOT_TOKEN" ]]; then
  "$ADB" -s "$TV_ADDR" shell "am broadcast \
    -a com.tvguardian.app.ACTION_CONFIGURE \
    -n '$PKG/.service.ConfigReceiver' \
    --es bot_token '$BOT_TOKEN' \
    --es parent_pin '$PARENT_PIN' \
    --ei weekday_min '$WEEKDAY_MIN' \
    --ei weekend_min '$WEEKEND_MIN' \
    --es hdmi1_name '$HDMI1_NAME' \
    --es hdmi2_name '$HDMI2_NAME' \
    --es hdmi3_name '$HDMI3_NAME' \
    --es timer_scope 'full_tv' \
    --es shorts_mode 'block' \
    --es test_message '電視時間管家已連線就緒！'"
else
  "$ADB" -s "$TV_ADDR" shell "am broadcast \
    -a com.tvguardian.app.ACTION_CONFIGURE \
    -n '$PKG/.service.ConfigReceiver' \
    --es parent_pin '$PARENT_PIN' \
    --ei weekday_min '$WEEKDAY_MIN' \
    --ei weekend_min '$WEEKEND_MIN' \
    --es hdmi1_name '$HDMI1_NAME' \
    --es hdmi2_name '$HDMI2_NAME' \
    --es hdmi3_name '$HDMI3_NAME' \
    --es test_message '電視時間管家安裝成功！'"
fi

echo ""
echo "✅ 全部完成！請看電視畫面上的「🔑 一次性配對碼（6位數）」，"
echo "👉 打開手機 Telegram 對你的 Bot（或家庭群組）傳送：/bind <6位數配對碼> 即可安全綁定家長帳號！"
