# PocketCube Server v1.0.0

はじめての公開版です。

Android のスマホで Minecraft: Java Edition のサーバーを動かすアプリです。

> NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.
> Minecraft 公式の製品ではありません。Mojang・Microsoft とは関係ありません。

## できること

- サーバーの種類: バニラ / Forge / NeoForge / Fabric / Quilt / Paper（Minecraft 1.18 以降）
- ワールドを複数作って切り替え
- コンソール、プレイヤー管理（ホワイトリスト・OP）、MOD の追加
- 毎日の自動バックアップ
- playit.gg を使った外からの接続（任意）
- 通知に状態・参加人数・停止ボタン。端末が熱いときや電池が少ないときも知らせます

## 動く環境

- Android 10 以上、64bit ARM（arm64-v8a）のみ
- メモリ 8GB 以上をおすすめ
- 確かめた機種は POCO F5（HyperOS）だけです
- Java 17（Forge 1.20.1）で動作を確認しました。Java 21 / 25 を使うバージョンはまだ試せていません

## インストール

下の `PocketCubeServer-1.0.0.apk` をダウンロードして開いてください。
「提供元不明のアプリ」の許可や、Play プロテクトのスキャンの確認が出ることがあります。くわしくは README を見てください。

SHA-256:

```
<ここに shasum -a 256 の結果を貼る>
```

## 知っておいてほしいこと

- 試作版（デバッグ版）を入れている人は、署名が違うので上書きできません。ワールドをバックアップしてから、試作版をアンインストールしてください
- サーバーを動かすとスマホが熱くなります。熱のこもる場所では使わないでください
- 外に公開するときはホワイトリストをオンにしてください

不具合は Issues に書いてもらえると助かります。
