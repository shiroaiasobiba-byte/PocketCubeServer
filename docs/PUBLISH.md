# 公開の手順（短い版）

くわしい説明は SIGNING_AND_RELEASE.md にあります。ここは順番だけです。

## 1. アカウント名
shiroaiasobiba-byte で README と Catalog.kt に入れてあります。

## 2. 署名した APK を作る
1. Android Studio で Build > Generate Signed App Bundle or APK > APK
2. Create new… で鍵を作る
   - 保存場所はプロジェクトの外（例: ~/keys/pocketcube.jks）。パスワードは忘れないように控える
   - Certificate の名前欄は「しろのAIあそびば」だけにする。本名・学校・住所は入れない（APK を見れば誰でも読めます）
3. release を選んで Create → app/release/app-release.apk ができる
4. 名前を PocketCubeServer-1.0.0.apk に変えて、ターミナルで `shasum -a 256 PocketCubeServer-1.0.0.apk`
5. 鍵ファイル（.jks）はバックアップする。なくすと更新を出せません

この APK を POCO F5 に入れて一度起動を確かめる。テストで入れた版は署名が違うので、先にワールドをバックアップしてアンインストールが必要です。

## 3. 普段の名前が入らないようにする
1. 新しいアカウントで GitHub の Settings > Emails を開き、「Keep my email addresses private」と「Block command line pushes that expose my email」をオン
2. そこに出る `数字+shiroaiasobiba-byte@users.noreply.github.com` を控える
3. プロジェクトのフォルダで（このフォルダだけに効きます）

       git init
       git config user.name "しろのAIあそびば"
       git config user.email "数字+shiroaiasobiba-byte@users.noreply.github.com"
       git config --get user.email   # ↑のアドレスが出ればOK

## 4. 非公開で上げる
1. 新しいアカウントで github.com/new → 名前 PocketCubeServer、Private で作る（README などは追加しない）
2. ターミナルで

       git add .
       git status          # .jks や local.properties が入っていないか見る
       git commit -m "PocketCube Server 1.0.0"
       git branch -M main
       git remote add origin https://shiroaiasobiba-byte@github.com/shiroaiasobiba-byte/PocketCubeServer.git
       git push -u origin main

   - URL に shiroaiasobiba-byte@ を入れておくと、Mac に保存してある今のアカウントのログインと混ざりません
   - パスワードを聞かれたら、新しいアカウントで作ったトークン（Settings > Developer settings > Personal access tokens > Fine-grained、このリポジトリだけ・Contents を Read and write）を入れる
3. GitHub の画面でコミットの名前が「しろのAIあそびば」になっているか見る

## 5. 公開する（ここからは誰でも見られます）
1. リポジトリの Settings > Danger Zone > Change visibility → Public
2. Releases > Draft a new release → タグ v1.0.0、タイトル「PocketCube Server 1.0.0」
3. 説明に docs/RELEASE_NOTES_v1.0.0.md を貼り、SHA-256 の所に手順2の結果を入れる
4. PocketCubeServer-1.0.0.apk を添付して Publish release
