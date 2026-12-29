# ほらこれ(horakore)

![スマホでタップした犬の写真が、TV に大きく映っている。家族は Android アプリからもブラウザからも使え、写真も動画も家の外のサーバーには送られない](docs/readme/hero.webp)

![QR コードを読むだけで参加できる。映るのはタップした 1 枚だけ。Android アプリなら動画も TV の音で楽しめる](docs/readme/points.webp)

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

- **拡大する:** 映っている間に「拡大する」を押し、2 本の指で広げると、TV でも同じところが大きくなります。ダブルタップでも拡大できます。画面を閉じるか、別の写真に替わると、全体の表示に戻ります。
- **回す:** 映っている間に「回転」を押すたびに、時計回りに 90 度ずつ回ります。写真を替えると元の向きに戻ります。スマホの写真は変わりません。
- **写真を消す:** 送った人のスマホの「TV から消す」か、リモコンの戻るボタンで消えます。
- **一覧から外す:** 写真の右上の × を押すと、ページの一覧から外れます。TV に映っていれば TV からも消えます。スマホの写真は消えません。
- **名前:** スマホのページで名前を入れておくと、写真の左下に出ます。名前はスマホのブラウザに保存されます。
- **QR コード:** 写真が映っている間も右下に小さく出ているので、途中からでも参加できます。拡大している間は隠れます。
- **写真の扱い:** TV のアプリが Web サーバーを兼ねていて、写真は家のネットワークの外に出ません。TV ではメモリに置くだけで、アプリを離れると消えます。
- **通信:** 暗号化なしの HTTP です。QR コードの合言葉を知らない相手からは受け取りません。合言葉はアプリを起動し直すと変わります。
- **使えない場所:** ゲスト用 Wi-Fi など、機器同士の通信を禁じているネットワークでは使えません。

### Android のスマホ用アプリで使う

スマホの写真が並び、タップした 1 枚がそのまま TV に映ります。APK は TV アプリに同梱していて、TV から直接配ります。

1. TV の QR コードをスマホで読み、開いたページの下にある「Android アプリもあります」を開いて、「アプリを入れる」からインストールします。
2. 同じページの「アプリで開く」を押すと、TV とつながります。次からはアプリを開くだけで自動でつながります。

- **写真を探す:** Android の写真選択画面をアプリに埋め込んでいます。スマホが Google フォトとつながっていれば、本体から消した写真も並びます。
- **対応しないスマホ:** 埋め込みには Android 14 以上と新しめのシステム更新が要ります。使えなければ、本体の写真をアプリが自分で並べます。前回見ていた位置から始まり、「年月で探す」で好きな月に飛べます。本体にない写真は「ほかの写真や動画」から選びます。
- **拡大と回転:** ブラウザ版と同じように、「拡大する」と「回転」で、写真を広げたり回したりできます。動画では使えません。
- **動画:** 写真と同じ画面でタップすると、TV で再生が始まります。音は TV から出ます。スマホの画面を消しても、別のアプリに移っても続きます。アプリを履歴から消すと終わります。
- **動画の操作:** 一時停止と早戻し、早送りは、送った人のスマホと TV のリモコン(決定、左右)でできます。
- **動画の変換:** 4K など TV がそのまま再生できない動画は、スマホで 1080p の H.264 に変換してから映すので、始まるまで待ちます。変換した動画は、新しい 3 本だけスマホのキャッシュに残します。
- **動画の扱い:** TV には保存せず、スマホから少しずつ受け取りながら再生します。配る相手は、つないでいる TV だけです。写真と違い、撮影場所などの付加情報も含む元のファイルを配ることがあります。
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

<details>
<summary>図に使った写真のクレジット</summary>

この README の図には、次の方々が CC0 で公開している写真を、切り抜くなどして使っています。ありがとうございます。

- 葉子: [コーギー](https://www.inaturalist.org/photos/101844340)、[丸太の猫](https://www.inaturalist.org/photos/117438481)
- o2k: [水に入った犬(動画にも使用)](https://www.inaturalist.org/photos/102536062)、[走る犬](https://www.inaturalist.org/photos/102536032)、[ペンギン](https://www.inaturalist.org/photos/108375598)
- Älven: [ソファの猫](https://www.inaturalist.org/photos/106654082)
- Rafael Torres: [ひまわり](https://www.inaturalist.org/photos/33348101)
- Marcus Tuah: [桜](https://www.inaturalist.org/photos/187254686)
- Murielle Desrois: [庭の子猫](https://www.inaturalist.org/photos/24004066)
- David Sankey: [桜と青空](https://www.inaturalist.org/photos/67880242)
- Brendan: [丸まった猫](https://www.inaturalist.org/photos/160557910)
- Jean-Paul Boerekamps: [ウミガメ](https://www.inaturalist.org/photos/168228254)
- Andra Waagmeester: [鹿](https://www.inaturalist.org/photos/34605107)
- Esteban Gastélum Leyva: [夕日の猫](https://www.inaturalist.org/photos/110293535)
- dctphoto: [八重桜](https://www.inaturalist.org/photos/69929105)
- Charlie Farrell: [子羊](https://www.inaturalist.org/photos/197484441)
- Dale Knox: [ラッコ](https://www.inaturalist.org/photos/141595343)
- Rachel Michetti: [コーヒー](https://github.com/scikit-image/scikit-image/blob/v0.22.0/skimage/data/coffee.png)(scikit-image のサンプル画像)

コーヒー以外は [iNaturalist](https://www.inaturalist.org/) に投稿された写真です。ライセンスと名前は [iNaturalist Open Data](https://github.com/inaturalist/inaturalist-open-data) で確かめました。

</details>
