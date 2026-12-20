# 署名した APK を作って GitHub で公開する手順（Mac + Android Studio）

自分用のメモです。初回は1時間くらい見ておくと安心です。

## 0. 先にやっておくこと

コード側の直しは済んでいます（パッケージ名 `jp.shiroai.pocketcube`、英語の免責文、versionCode 7 / 1.0.0）。残りは次の2つです。

1. **リポジトリの URL**: README と `Catalog.kt` に shiroaiasobiba-byte で入れてあります
2. **試作版のワールドを移す**
   - 試作版（デバッグ署名）と公開版（自分の鍵で署名）は署名が違うので、上書きできません
   - アンインストールすると `Android/data/<パッケージ名>/` の中のワールドも消えるので、先にバックアップを PC にコピーしておく

## 1. 鍵（キーストア）を作る

鍵は「このアプリを作ったのは自分です」という印です。
**なくすと、二度と同じアプリとして更新を出せません。** Google にも復元はできません。
盗まれると、他人が自分のふりをしたアプリを作れてしまいます。

1. Android Studio でプロジェクトを開く
2. メニューの **Build > Generate Signed App Bundle or APK…** を選ぶ（バージョンによっては「Generate Signed Bundle / APK…」）
3. **APK** を選んで Next
4. Module は `app`
5. **Key store path** の下の **Create new…** を押す
6. 次のように入れる

   | 項目 | 入れるもの |
   |---|---|
   | Key store path | `~/keys/pocketcube-release.jks`（**プロジェクトのフォルダの外**に置く） |
   | Password | 長くて推測されにくいパスワード |
   | Alias | `pocketcube` など |
   | Key の Password | Android の公式手順では、キーストアと同じにするのがおすすめとされています |
   | Validity (years) | 25 以上（公式のおすすめ。初期値のままで大丈夫なことが多い） |
   | Certificate | First and Last Name に「しろのAIあそびば」など。全部埋めなくてもよい |

7. OK を押す

### 鍵とパスワードの保管

- `.jks` ファイルは2か所以上にコピーしておく（例: USB メモリと、自分だけが見られるクラウドの保管場所）
- パスワードとエイリアスはパスワード管理アプリなどにメモする。`.jks` と同じ場所にパスワードを書いたメモを置かない
- 人に送らない。Discord や GitHub に上げない

## 2. 署名した APK を作る

1. さっきの画面に戻ったら、Key store path・パスワード・Alias が入っていることを確認して Next
2. **Destination Folder** を確認する（初期値は `app/release` のことが多い）
3. Build Variants は **release** を選ぶ
4. **Signature Versions** が出たら **V1** と **V2** にチェック（**V3** があればそれも）
   - minSdk が 29 なので、実際に使われるのは V2 以降です。V1 はつけても害はありません
   - 新しい Android Studio では、この欄が出ないこともあります。そのときは自動で決まります
5. **Create** を押す
6. 右下に「APK(s) generated successfully」の通知が出たら **locate** を押す

APK は次のどちらかにできます。

- 手順2で決めたフォルダ（例: `app/release/app-release.apk`）
- `app/build/outputs/apk/release/app-release.apk`

### パスワードを毎回入れたくないとき（任意）

`app/build.gradle.kts` にパスワードを直接書かないこと。
プロジェクトの直下に `keystore.properties` を作って、そこに書いて読み込む方法が公式に紹介されています。
このファイルは絶対に Git に入れない（下の「コミットしないもの」を参照）。

## 3. 名前を変えて、SHA-256 を出す

ターミナルで:

```sh
cd ~/AndroidStudioProjects/PocketCubeServer   # 自分のプロジェクトの場所
cp app/release/app-release.apk ~/Desktop/PocketCubeServer-1.0.0.apk
cd ~/Desktop
shasum -a 256 PocketCubeServer-1.0.0.apk
```

出てきた64文字の英数字が SHA-256 です。リリースノートの `<ここに shasum -a 256 の結果を貼る>` に貼ります。

ファイルにしておきたいときは:

```sh
shasum -a 256 PocketCubeServer-1.0.0.apk > SHA256SUMS.txt
```

### 署名を確かめる（任意）

```sh
~/Library/Android/sdk/build-tools/<バージョン>/apksigner verify --verbose --print-certs ~/Desktop/PocketCubeServer-1.0.0.apk
```

`Verified using v2 scheme (APK Signature Scheme v2): true` などが出れば OK です。
`<バージョン>` は `ls ~/Library/Android/sdk/build-tools/` で確かめる。

### 入れてみる

公開する前に、自分のスマホで一度入れて動かしてみる。

1. 試作版をアンインストール（ワールドは退避済みであること）
2. `PocketCubeServer-1.0.0.apk` をスマホに送って入れる
3. 新規ワールドを作って起動、PC から入れるか確かめる

## 4. GitHub に公開する（手で）

### リポジトリの準備

1. GitHub で新しいリポジトリ `PocketCubeServer` を作る（Public）
2. 次のファイルをリポジトリの直下に置く
   - `README.md`（shiroaiasobiba-byte で書き換え済み）
   - `LICENSE`（作者名は「しろのAIあそびば」で入れてあります）
   - `THIRD_PARTY_NOTICES.md`
3. `.gitignore` に次を足してからコミット・プッシュする

   ```
   *.jks
   *.keystore
   keystore.properties
   local.properties
   app/release/
   *.apk
   ```

### リリースを作る

1. リポジトリのページの右側の **Releases** → **Draft a new release**
2. **Choose a tag** に `v1.0.0` と入れて **Create new tag**。Target は `main`
3. タイトル: `PocketCube Server v1.0.0`
4. 説明: `RELEASE_NOTES_v1.0.0.md` の中身を貼る（SHA-256 を入れ忘れない）
5. 下の枠に `PocketCubeServer-1.0.0.apk` をドラッグ（作ったなら `SHA256SUMS.txt` も）
6. **Set as the latest release** にチェック
7. **Publish release**

公開したら:

- GitHub がアップロードしたファイルの SHA-256 を自動で出してくれるので、ファイルの横に出る値が手元の値と同じか見比べる
- スマホのブラウザで Releases のページを開いて、ダウンロードから入れるまで一通り試す

## コミットしないもの

| もの | 理由 |
|---|---|
| `*.jks` / `*.keystore`（鍵） | 盗まれると、なりすましのアプリを作られる |
| `keystore.properties`、パスワードを書いたメモ | 鍵と同じく危ない |
| `local.properties` | 自分の Mac の SDK の場所が入っている（もともと .gitignore 済み） |
| `app/release/`、`*.apk` | APK はリポジトリではなく Releases に置く |
| `build/`、`.gradle/`、`.idea/` | 自動で作られるファイル（もともと .gitignore 済み） |
| playit の鍵、ログ、ワールドのデータ | 自分の環境の情報が入っている |

もし鍵やパスワードを間違ってプッシュしてしまったら、削除するだけでは履歴に残ります。
その鍵はもう使わず、まだ誰にも配っていなければ新しい鍵を作り直してください。

## 次の更新を出すとき

1. `versionCode` を1つ上げ、`versionName` も上げる
2. **同じ鍵**で手順2〜4をくり返す
3. タグは `v1.0.1` のように新しくする

## 2027年からの「開発者の確認」について

Google は 2027年1月から、Play ストアの外で配るアプリにも開発者の確認を世界中で順番に求めていく予定です。
確認を済ませないと、使う人は一度だけ面倒な設定（開発者向けオプション、1日待つなど）をしないと入れられなくなる見込みです。

- 無料の「限定配布」アカウントは、配れる端末が50台までなので、一般公開には向きません
- 一般公開なら、Android Developer Console の通常アカウント（登録料25ドル、身分証の確認あり）で、パッケージ名と署名鍵を登録する形になります
- 登録にはパッケージ名と署名鍵が関わるので、手順0でパッケージ名をきちんと決めることと、手順1で作った鍵をなくさないことが、ここでも大事になります

急ぐ必要はありませんが、2027年の前半には考えておくとよさそうです。
