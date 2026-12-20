# WearSpeed

Galaxy Watch 4 Classic（Wear OS）用的極簡 GPS 速度表。

- 全螢幕大字 km/h，GPS 訊號狀態與精度
- 自適應平滑（EMA）＋低速死區，數字不亂跳
- 本趟最高速、距離（只採用精度 ≤ 20 m 的定位）
- 前台服務 + Wear OS 進行中活動，畫面常亮
- 長按畫面結束

設計參考 Google 官方範例 [android/wear-os-samples SpeedTracker](https://github.com/googlesamples/android-SpeedTracker)（Apache-2.0），程式碼為重新撰寫。

每次 push 到 main，GitHub Actions 會自動編譯並把 `WearSpeed.apk` 放到 Releases 的 `latest`。
