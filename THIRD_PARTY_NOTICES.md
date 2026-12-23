# サードパーティのソフトウェアについて

PocketCube Server が使っている、ほかの人が作ったソフトウェアの一覧です。
「APK に入っているもの」と「APK には入っておらず、使うときにダウンロードするもの」に分けています。

## 1. APK に入っているもの

### XZ for Java

- 用途: Termux のパッケージ（.deb）の中身が xz 圧縮なので、それを展開するために使っています
- バージョン: 1.10
- 配布元: https://tukaani.org/xz/java.html
- ライセンス: BSD Zero Clause License (0BSD)
  - 1.10 から 0BSD になりました（1.9 以前はパブリックドメイン）。0BSD は表示の義務がありませんが、感謝をこめて載せています

```
Copyright (C) The XZ for Java authors and contributors

Permission to use, copy, modify, and/or distribute this
software for any purpose with or without fee is hereby granted.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL
WARRANTIES WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED
WARRANTIES OF MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL
THE AUTHOR BE LIABLE FOR ANY SPECIAL, DIRECT, INDIRECT, OR
CONSEQUENTIAL DAMAGES OR ANY DAMAGES WHATSOEVER RESULTING FROM
LOSS OF USE, DATA OR PROFITS, WHETHER IN AN ACTION OF CONTRACT,
NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF OR IN
CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
```

### Kotlin 標準ライブラリ

- 用途: アプリは Kotlin で書いているので、APK に Kotlin の標準ライブラリが入ります
- 配布元: https://kotlinlang.org/
- ライセンス: Apache License 2.0
- Copyright JetBrains s.r.o. and Kotlin Programming Language contributors
- ライセンス本文: https://www.apache.org/licenses/LICENSE-2.0

### libdatachannel-java（統合版の通信の部品、Android 用）
- 用途: 統合版（PowerNukkitX）の NetherNet（WebRTC）の通信。PowerNukkitX が配っていない Android 用を、scripts/build-libdatachannel-android.sh でビルドして同梱しています
- 置き場所: app/src/main/jniLibs/arm64-v8a/libdatachannel-java.so（このリポジトリにも、ビルドしたものを入れてあります）
- 入っているもの: libdatachannel-java（MIT）、libdatachannel（MPL-2.0）、libjuice（MPL-2.0）、usrsctp（BSD-3-Clause）、libsrtp（BSD-3-Clause）、plog（MIT）、nlohmann/json（MIT）、Mbed TLS（Apache-2.0）
- ソース: https://github.com/opencollab-incubator/libdatachannel-java と、その submodule。どのコミット・どの版から作ったかは app/src/main/jniLibs/arm64-v8a/libdatachannel-java.BUILD-INFO.txt に書いてあります。Mbed TLS は https://github.com/Mbed-TLS/mbedtls の、同じファイルに書いた版です
- ライセンスの本文: app/src/main/assets/licenses/（APK にも入っていて、アプリの「設定 → オープンソースライセンス → 全文を見る」で読めます）
- 変更: ソースは変えていません。ビルドのときに、jni/src/init.cpp の Android では使えない部分（musl 向けのスレッドの設定）を外す行だけ足すことがあります（scripts/build-libdatachannel-android.sh を参照）

## 2. APK には入っておらず、使うときにダウンロードするもの

次のものはこのリポジトリにも APK にも入っていません。
アプリを使う人の端末が、それぞれの配布元から直接ダウンロードします。
使うときは、それぞれのライセンスや利用規約に従ってください。

### Minecraft: Java Edition サーバー（Mojang）

- 配布元: Mojang の公開しているバージョン一覧（piston-meta.mojang.com）から取得
- ライセンス: Minecraft EULA（https://aka.ms/MinecraftEULA）
- サーバーを起動するには、使う人がご自身で EULA に同意する必要があります。アプリが代わりに同意することはありません
- Minecraft は Mojang AB の商標です。このアプリは Minecraft 公式の製品ではありません。Mojang・Microsoft が承認したものではなく、関係もありません
- NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.

### OpenJDK（Termux のパッケージ）

- パッケージ: openjdk-17 / openjdk-21 / openjdk-25 と、それが必要とするライブラリ
- 配布元: Termux（https://termux.dev/）のパッケージ置き場 packages-cf.termux.dev
- ライセンス: GNU General Public License version 2 with the Classpath Exception（Termux のパッケージ情報では GPL-2.0）
- ソースコード: Termux のビルド手順は https://github.com/termux/termux-packages 、OpenJDK 本体のソースは https://github.com/openjdk にあります
- アプリは OpenJDK を自分の中に組み込まず、別のプログラム（別プロセス）として起動するだけです

OpenJDK と一緒にダウンロードされる主なライブラリと、Termux のパッケージ情報に書かれているライセンスです（バージョンによって増減します）。

| パッケージ | ライセンス |
|---|---|
| libandroid-shmem | BSD 3-Clause |
| libandroid-spawn | BSD 2-Clause |
| libiconv | LGPL-2.1, GPL-3.0 |
| libjpeg-turbo | IJG, BSD 3-Clause, Zlib |
| zlib | Zlib |
| littlecms | MIT |
| alsa-lib / alsa-plugins | LGPL-2.1 |
| ca-certificates | MPL-2.0 |

ほかのパッケージのライセンスは、termux-packages の各パッケージの build.sh に書かれています。

### サーバーソフト（MOD ローダーなど）

| ソフト | 配布元 | ライセンス |
|---|---|---|
| Minecraft Forge | maven.minecraftforge.net | LGPL-2.1 ほか（インストーラーが取ってくるライブラリはそれぞれのライセンス） |
| NeoForge | maven.neoforged.net | LGPL-2.1 ほか |
| Fabric Loader / Fabric サーバーランチャー | meta.fabricmc.net | Apache License 2.0 |
| Quilt Loader / Quilt インストーラー | meta.quiltmc.org, quiltmc.org | Apache License 2.0 |
| Paper | fill.papermc.io | GPL-3.0 と MIT の混在（詳しくは PaperMC のリポジトリ） |
| PowerNukkitX（統合版のサーバー） | GitHub のリリース（github.com/PowerNukkitX/PowerNukkitX） | LGPL-3.0（jar の中のライブラリはそれぞれのライセンス）。起動時のライセンス確認は、準備画面で利用者本人がチェックしたときだけ省きます |

正確なライセンスは、それぞれの配布元やリポジトリで確かめてください。

### playit.gg エージェント（任意）

- 用途: 外から接続できるようにする（設定で「準備する」を押したときだけダウンロード）
- 配布元: Termux User Repository（TUR）の Android 向けビルド（tur.kcubeterm.com、または GitHub の termux-user-repository/dists）
- 元のソース: https://github.com/playit-cloud/playit-agent
- ライセンス: BSD 2-Clause License
- playit.gg のサービスを使うには、使う人がご自身で playit.gg のアカウントを作り、利用規約（https://playit.gg/terms）に同意する必要があります

```
Copyright 2022 Developed Methods LLC

Redistribution and use in source and binary forms, with or without modification, are permitted provided that the following conditions are met:

1. Redistributions of source code must retain the above copyright notice, this list of conditions and the following disclaimer.

2. Redistributions in binary form must reproduce the above copyright notice, this list of conditions and the following disclaimer in the documentation and/or other materials provided with the distribution.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.

```
