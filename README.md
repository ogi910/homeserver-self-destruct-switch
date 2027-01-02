# Server Kill Switch

外出先のスマホ（Android 8.0以上）から、自宅のWindows PCやUbuntuのサーバを停止するアプリです。
1つのボタンで、VPNへの接続、SSHでの停止の指示、VPNの切断を行います。

[Open SSTP Client](https://github.com/kittoku/Open-SSTP-Client) v1.10.3（MIT License）を改造した非公式のアプリで、元の作者とは関係ありません。
このアプリについての質問や不具合は、元の作者ではなく、このリポジトリのIssuesに書いてください。

## ダウンロード

[Releases](https://github.com/ogi910/homeserver-self-destruct-switch/releases/latest) から、スマホ用と、停止したいサーバ用の2つを入手します。

- スマホ：`server-kill-switch-（バージョン）.apk`
- Windows PC：`server-kill-switch-windows-（バージョン）.zip`（展開して使います）
- Ubuntu：`server-kill-switch-ubuntu-（バージョン）.tar.gz`

初めて入れるときは、確認の画面が出ることがあります。ストアを通さずに配布しているためです。このページから入手したファイルであることを確かめてから、画面の案内に従って許可してください。

## 使い方

### 1. VPNサーバの準備

停止したいPC（または同じネットワークの機器）で SoftEther VPN Server と VPN Azure を設定します。

1. 停止専用の仮想HUBを作り、その中にユーザーを作ります。
2. その仮想HUBで SecureNAT を有効にします。アドレスは自宅のネットワークと重ならない範囲にします（例：`192.168.230.x`）。
3. この仮想HUBにはローカルブリッジを作りません。

### 2. スマホの登録

アプリの「Server Kill Switch の登録用公開鍵をコピー」を押し、コピーした文字列を、停止したいサーバに送ります。

- Windows：展開したzipの中の `setup.cmd` を実行して、送った文字列を貼り付けます。
- Ubuntu：次のコマンドを実行して、送った文字列を貼り付けます。

  ```
  tar xzf server-kill-switch-ubuntu-*.tar.gz
  sudo bash server-kill-switch-ubuntu/setup.sh
  ```

どちらも停止専用のユーザー `sshstop` を作り、「接続テスト」と「約1分後に停止」だけを許可します。スマホを追加するときは、もう一度実行します。

以前の手順でLinuxのrootに鍵を登録した場合は、そのままでも使えます。Ubuntuでは `setup.sh` に切り替えると、rootでSSH接続する必要がなくなります。

### 3. アプリの入力

必須の項目をすべて入力します。アプリの「3. 停止するサーバの設定」に入力する値は、`setup.cmd`（Ubuntuでは `setup.sh`）の最後に表示されます。

### 4. 接続テスト

「接続テスト」を押します。初回は、表示された指紋がサーバ側のものと同じか確認します。
成功したら「サーバを停止」ボタンとウィジェットを使えます。ウィジェットで停止するときは、蓋を上にスワイプして開き、赤いボタンを押します。

## 注意

- 停止すると、保存していないデータは失われることがあります。
- ルーターのポートは開けないでください。接続はVPN経由だけで行います。
- `setup.cmd` で変更したWindowsの設定は `uninstall.cmd` で元に戻せます。Windows Proで動作を確認しています。Homeでは未確認です。
- `setup.sh` で変更したUbuntuの設定は `sudo bash /var/lib/server-kill-switch/uninstall.sh` で元に戻せます。Ubuntu Server の実機では未確認です。
- Ubuntuでは、停止を受け付けてから電源が切れるまでの間、もう一度指示を送ると「ログインできませんでした」と表示されます。停止の直前は、Ubuntuが新しいログインを断るためです。
- 会社や学校が管理するPCでは使わないでください。

## アプリが扱う情報

- 入力した接続先やパスワードは、スマホの中に保存します。開発者には送りません。
- VPNの設定は、Androidのバックアップ機能でGoogleアカウントに保存されることがあります。サーバに接続するための秘密鍵は、バックアップの対象外です。
- 通信する相手は、入力したVPNの接続先と、停止するサーバです。

## 開発

- 追加したコード: `app/src/main/java/kittoku/osc/remote/`
- APKと、Windows用・Ubuntu用スクリプトの作成: GitHub Actionsの「Build APK」。APKの署名鍵はリポジトリに置かず、Secretsの `SIGNING_KEY_P12_BASE64` と `SIGNING_KEY_PASSWORD` から渡します
- 自動テスト: GitHub Actionsの「Test widget on emulator」を手動で実行。Ubuntu用スクリプトは「Test Ubuntu scripts」で、変更のたびに実行

## ライセンス

[MIT License](LICENSE) です。元のアプリの作者は KOBAYASHI Ittoku 氏、貢献者は [CONTRIBUTORS.md](CONTRIBUTORS.md) のとおりです。
アプリに含まれるライブラリのライセンスは、[licenses.txt](app/src/main/res/raw/licenses.txt) にまとめています。
使用は自己責任でお願いします。
