# APK仕分け (app.roze.apksorter)

フォルダ (Download 前提) 内の APK / APKM / XAPK / APKS を、実行ボタンで
アプリ別フォルダへ移動する Android アプリ。フレームワークのみ・外部依存なし・権限ゼロ (SAF のフォルダ許可だけ)。

- versionCode は **1 で固定** (上書きの上げ下げを自由にするためのユーザー決定ルール)。versionName だけ上げる。
- 入力フォルダと出力フォルダは別々に選べる。出力未選択なら入力フォルダの中にアプリ別フォルダを作る (v1.2.0)。
- 「サブフォルダの中も対象にする」を ON にすると、直下のサブフォルダ1階層目の中の対象ファイルも仕分けする
  (仕分け済みファイルを別フォルダへ回収する用途)。空になったサブフォルダは削除する。
  既に正しいフォルダにあるファイルはそのままにする。出力フォルダが入力のサブフォルダの場合はその中身を対象にしない。
- 対象は入力フォルダ直下 (+ オプションでサブフォルダ内) の `.apk` / `.apkm` / `.xapk` / `.apks`。
  バンドル (APKM / XAPK / APKS) は解凍せず1ファイルのまま移動する。
- UI: ImageToolbox風のグループカード構成（角丸20dpのカード、ピル型ボタン、セクションラベル）。色はAMOLED黒基調＋青アクセント。ステータスバー／ナビゲーションバーと被らないよう `fitsSystemWindows` でインセット対応済み (v1.1.0)
- アイコン: 下矢印＋3区画トレイ（ダウンロードして仕分ける、の図） (v1.1.0)

## 判定順 (パッケージ名は意図的に偽装される場合があるので信用しない)

1. ファイル名キーワードルール (アプリ内で編集可、キーワード=フォルダ名、1行1件)
2. 表示名 (ラベル) の正規化。バンドルは同梱の manifest.json / info.json → base.apk の順で特定する
3. パッケージ名からの推定 (部分一致、最後の手段。表示名と食い違う場合は表示名が勝つ = 偽装とみなす)

既定ルールは元アプリ名のキーワードだけで決める:

```
youtube music=YouTube Music
ytm=YouTube Music
instagram=Instagram
insta=Instagram
twitter=Twitter
youtube=YouTube
```

パッチのブランド名 (Piko / Morphe / RVX / ReVanced) 単独では決めない。
Piko には Instagram 版と Twitter 版があり、Morphe / RVX には YouTube 版と YouTube Music 版があるため。
ブランド名しか無いファイル名は表示名の判定に落ちる。v1.0.0 の既定ルールが保存されている場合は起動時に新既定へ差し替える。

## 特別条件

表示名が `X` / `X HD` のもの、パッケージが Twitter 系のもの、ファイル名ルールで
twitter と判定されたものは、フォルダ名を必ず **Twitter** にする (X というフォルダは作らない)。

## 移動の仕様

- 汎用名 (base / app / download 等) は移動時に `フォルダ名_バージョン.拡張子` へ改名する (拡張子は元のまま)
- 同名があればバージョン/連番を付けて回避する
- コピーのバイト数が一致した時だけ元ファイルを消す (= 移動)
- 判定できないものは残して、結果欄に理由つきで出す

## ビルド

前提: JDK 17、Android SDK 36、Gradleラッパー（このリポジトリに含まれる）。

```
export JAVA_HOME=<JDK 17>
export ANDROID_HOME=<Android SDK>
bash gradlew assembleRelease --no-daemon
# -> app/build/outputs/apk/release/app-release-unsigned.apk
# zipalign 後、自分のリリース用キーストアで apksigner 署名してください
```

## バージョン付け
- versionCode は **1 で固定**（全ビルド同値。どの版からどの版へも上書きインストールできるようにするため）。上げるのは versionName だけ
