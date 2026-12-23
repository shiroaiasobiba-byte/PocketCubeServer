# 統合版の通信の部品（libdatachannel-java.so）を Mac でビルドする

統合版 26.60 以降は NetherNet（WebRTC）というつなぎ方でしか入れません。
PowerNukkitX はその部品に改造版の libdatachannel-java を使っていて、Android 用は配布されていません。
そこで、PowerNukkitX に入っている版と同じコミットから、Android（arm64-v8a）用を自分でビルドしてアプリに入れます。

## 1. 道具を入れる（初回だけ）
1. Android Studio を開き、⌘ + , で Settings を開く
2. Languages & Frameworks → Android SDK →「SDK Tools」タブ
3. 「NDK (Side by side)」と「CMake」にチェックを入れて Apply（NDK は約1GB）
4. ターミナルで `git --version` を実行。入っていなければ `xcode-select --install`

Java は Android Studio に付いているもの（jbr）をスクリプトが自動で使います。

## 2. ビルドする
ターミナルで、PocketCubeServer のフォルダに移動して:

```bash
bash scripts/build-libdatachannel-android.sh
```

- 初回は 15〜30分ほどかかります（改造版のリポジトリの取得、Java のコンパイル、C++ のビルド）
- 作業用のファイルは `.native-build/` にできます（Git には入りません）
- 最後に「native メソッド ○個中、足りないもの 0 個」「できました」と出れば成功です
- できたファイル: `app/src/main/jniLibs/arm64-v8a/libdatachannel-java.so`（どの版から作ったかは同じフォルダの BUILD-INFO.txt）

## 3. アプリに入れて試す
1. Android Studio でアプリをビルドして POCO F5 に入れる（.so は APK に入ります）
2. 統合版のワールドを起動すると、コンソールに「通信の部品は、アプリに入っているもの…を使います」と出る
3. 「NetherNet signalling listening on tcp/19132」のような行が出て「起動完了」まで進むか
4. 同じ Wi-Fi の統合版 26.70 から入れるか

## うまくいかないとき
- 「足りない: …」と出た: PowerNukkitX と版が合っていません。その行をそのまま送ってください
- ビルドのエラー: 最後の 30 行くらいを送ってください
- 別のコミットで試す: `LDS_COMMIT=<コミット> bash scripts/build-libdatachannel-android.sh`
- PowerNukkitX の別の版に合わせる: `PNX_TAG=3.0.9 bash scripts/build-libdatachannel-android.sh`
  （アプリで選ぶ PowerNukkitX の版と、ビルドに使った版をそろえてください）

## ライセンス
できる .so には libdatachannel（MPL-2.0）、libjuice（MPL-2.0）、usrsctp・libsrtp（BSD-3-Clause）、
mbedTLS（Apache-2.0）、libdatachannel-java（MIT）が入ります。ソースは
https://github.com/opencollab-incubator/libdatachannel-java （BUILD-INFO.txt のコミット）と、その submodule にあります。
