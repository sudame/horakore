# ほらこれ(horakore)

スマホで選んだ写真だけを、Google TV に映すアプリです。スマホの画面を丸ごと映すわけではないので、ほかの写真を見られる心配がありません。家族や友だちが、それぞれのスマホから同時に使えます。

| モジュール | 内容 | パッケージ名 |
| --- | --- | --- |
| `:app` | TV アプリ。写真を映し、スマホ用のページとアプリを配る | `io.github.sudame.horakore.tv` |
| `:phone` | Android スマホ用アプリ。TV アプリに同梱する | `io.github.sudame.horakore` |

Kotlin と Jetpack Compose で書いています。動作確認には Nebula Capsule 3(Android 14)を使っています。

## できること

写真はタップするまで TV に送られません。ブラウザだけで使えます。よく使う人向けに、Android のスマホ用アプリもあります。

### ブラウザで使う

1. TV でアプリを開くと QR コードが出ます。同じ Wi-Fi のスマホで読むと、ブラウザで専用のページが開きます。
2. 「写真を選ぶ」で見せたい写真をまとめて選びます。写真はスマホのページに並ぶだけで、まだ TV には送られません。
3. タップした写真が TV に映ります。何人でも同時に使えて、最後にタップされた写真に切り替わります。

- **写真を消す:** 送った人のスマホの「TV から消す」か、リモコンの戻るボタンで消えます。
- **名前:** スマホのページで名前を入れておくと、写真の左下に出ます。名前はスマホのブラウザに保存されます。
- **QR コード:** 写真が映っている間も右下に小さく出ているので、途中からでも参加できます。
- **写真の扱い:** TV のアプリが Web サーバーを兼ねていて、写真は家のネットワークの外に出ません。TV ではメモリに置くだけで、アプリを離れると消えます。
- **通信:** 暗号化なしの HTTP です。QR コードの合言葉を知らない相手からは受け取りません。合言葉はアプリを起動し直すと変わります。
- **使えない場所:** ゲスト用 Wi-Fi など、機器同士の通信を禁じているネットワークでは使えません。

### Android のスマホ用アプリで使う

スマホの写真が撮影日ごとに並び、タップした 1 枚がそのまま TV に映ります。APK は TV アプリに同梱していて、TV から直接配ります。

1. TV の QR コードをスマホで読み、開いたページの下にある「Android アプリもあります」を開いて、「アプリを入れる」からインストールします。
2. 同じページの「アプリで開く」を押すと、TV とつながります。次からはアプリを開くだけで自動でつながります。

- **写真を探す:** 前回見ていた位置から始まり、「年月で探す」で好きな月に飛べます。
- **スマホ本体にない写真:** Google フォトにだけ残っている写真などは、「ほかの写真を選ぶ」で Android 標準の選択画面から選びます。
- **自動接続:** 最初につないだときに TV から変わらない合言葉を受け取り、スマホに保存します。TV の IP アドレスが変わったら、mDNS(`_horakore._tcp`)で探し直します。
- **更新:** TV アプリを新しくしたら、同じ場所の「アプリを入れる」をもう一度押します。上書きできるのは同じ debug 鍵で署名した APK だけなので、いつも同じ Mac でビルドします。

### 動作環境

Android 17 以降の TV で動かすには、`ACCESS_LOCAL_NETWORK` の許可を求める処理を足す必要があります(Nebula Capsule 3 は Android 14 なので不要です)。

開発の流れは「クラウドで開発 → PR → Mac で pull してビルド → 実機で確認 → main にマージ」です。

## Mac でビルドして実機に入れる

必要なのは [mise](https://mise.jdx.dev/) だけです。JDK と Android SDK のバージョンはリポジトリで管理し、Android SDK は `.android-sdk/` に入ります。シェル全体の設定は変わりません。

初回だけ:

```sh
mise trust
mise install      # JDK
mise run setup    # Android SDK(android-sdk-license に同意したものとして進みます)
```

以降は、実機に adb でつないだ状態で次を実行します。

```sh
git pull
mise run deploy
```

- スマホ用アプリだけを adb で直接入れるときは `mise run deploy-phone` です。`mise run deploy` で TV に入る APK にも、スマホ用アプリが同梱されます。
- テストは `mise run test`、Lint は `mise run lint` です。
- ビルドだけなら `mise run build` です。APK は `app/build/outputs/apk/debug/app-debug.apk` にできます。
- 複数の機器がつながっているときは、`ANDROID_SERIAL=<IP>:<ポート> mise run deploy` のように入れ先を指定します。

## クラウドでビルドする

環境側で `dl.google.com` への通信を許可し、環境変数 `ANDROID_HOME` を設定して `scripts/setup-android-sdk.sh` を実行しておきます。あとは `./gradlew assembleDebug` でビルドできます。

## CI

PR を作るか更新すると、GitHub Actions がテスト(`test`)、Lint(`lint`)、デバッグビルド(`build-app` と `build-others`)を同時に実行します。対象は全モジュールです。全部が成功したときだけ `check` が成功します。`lint-workflows` は [arbitre](https://github.com/jdx/arbitre)(旧 jactionlint)でワークフローを検査します。手元では `mise run lint-workflows` で同じ検査ができます。

失敗したときは、実行ページの Artifacts からレポートを取れます。配布の自動化(CD)はしていません。
