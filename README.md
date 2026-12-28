# Server Kill Switch

外出先のスマホ（Android 8.0以上）から、自宅のWindows PCやLinuxサーバを停止するアプリです。
1つのボタンで、VPNへの接続、SSHでの停止の指示、VPNの切断を行います。

[Open SSTP Client](https://github.com/kittoku/Open-SSTP-Client) v1.10.3（MIT License）を改造した非公式のアプリで、元の作者とは関係ありません。

## 使い方

### 1. VPNサーバの準備

停止したいPC（または同じネットワークの機器）で SoftEther VPN Server と VPN Azure を設定します。

1. 停止専用の仮想HUBを作り、その中にユーザーを作ります。
2. その仮想HUBで SecureNAT を有効にします。アドレスは自宅のネットワークと重ならない範囲にします（例：`192.168.230.x`）。
3. この仮想HUBにはローカルブリッジを作りません。

### 2. スマホの登録

アプリの「Server Kill Switch の登録用公開鍵をコピー」を押し、コピーした文字列を、停止したいサーバに送ります。

- Windows：`windows` フォルダーをPCに保存し、`setup.cmd` を実行して、送った文字列を貼り付けます。
- Linux：停止に使うユーザー（rootなど）の `~/.ssh/authorized_keys` に、送った文字列を1行で追記します。

### 3. アプリの入力

必須の項目をすべて入力します。アプリの「3. 停止するサーバの設定」に入力する値は、Windowsでは `setup.cmd` の最後に表示されます。

### 4. 接続テスト

「接続テスト」を押します。初回は、表示された指紋がサーバ側のものと同じか確認します。
成功したら「サーバを停止」ボタンとウィジェットを使えます。ウィジェットで停止するときは、蓋を上にスワイプして開き、赤いボタンを押します。

## 注意

- 停止すると、保存していないデータは失われることがあります。
- ルーターのポートは開けないでください。接続はVPN経由だけで行います。
- `setup.cmd` で変更したWindowsの設定は `uninstall.cmd` で元に戻せます。Windows Proで動作を確認しています。Homeでは未確認です。
- 会社や学校が管理するPCでは使わないでください。

## 開発

- 追加したコード: `app/src/main/java/kittoku/osc/remote/`
- APK: GitHub Actionsの「Build APK」の実行結果からダウンロード
- 自動テスト: GitHub Actionsの「Test widget on emulator」を手動で実行

---

以下は元のREADMEです（このアプリでは省いた機能の説明も含みます）。

---

# Open SSTP Client for Android <img src="https://github.com/kittoku/Open-SSTP-Client/raw/main/images/icon.png" height="40">
This is an open-sourced Secure Socket Tunneling Protocol (MS-SSTP) client for Android, developed for accessing to 
[VPN Azure Cloud](https://www.vpnazure.net/) (or [SoftEther VPN Server](https://www.softether.org/)). 
So no test with other servers is done. Its behavior may be still unstable.

## Installation
You can download and install the latest version via [Google Play](https://play.google.com/store/apps/details?id=kittoku.osc).
Some of previous versions are released as apk file on [the releases page](https://github.com/kittoku/Open-SSTP-Client/releases).

## Usage
Enter `Host`, `Username` and `Password` preferences and turn the switch on. If a key icon gets to show on 
the right side of the status bar, establishing a VPN connection has been succeeded. To disconnect 
the connection, turn the switch off in the home tab or tap the notification. You can save/load the 
profile from the upper-right option menu.  
<br>
<img src="images/example_home.png" width=20%>
<img src="images/example_setting_1.png" width=20%>
<img src="images/example_setting_2.png" width=20%>
<img src="images/example_tile.png" width=20%>


## Setting tab
Some settings to be noted are written below:

### Specify Trusted Certificates (SSL Layer)
If you choose a certain directory, the client uses ONLY certificates in the directory, but the default 
certificate store. I made this option for debugging.  
  
This preference is displayed as `Add Trusted Certificates` in v1.7.0 or older.

### PPP Network Protocol
You can choose what network protocol PPP layer tries enabling. Remember, IPv6 option just gives the device 
a link local address, never guarantees that you can communicate perfectly with IPv6 protocol.

### Custom DNS Server Address
You can specify DNS server to use in this option. Packets associated with this address is routed to 
the VPN tunnel. If you specify a IPv4(v6) address and disable IPv4(v6) network,
domain names possibly cannot be resolved.

### Enable App-Based Rule
With `Select Allowed/Disallowed Apps` option, you can specify the apps which can/cannot use the VPN tunnel.
Even allowed apps cannot use the VPN tunnel if their routes are not on the routing table.
So when you use this option, enabling `Add Default Route` option is recommended.


## Notice
* `Host` preference can also contain IP address, but cannot include a port number. You can configure it in
the setting tab.

* Your device needs to install a self-signed certificate and
 disable `Verify Hostname` option to access to a server using it
 
* A server must enable DHCP
 
* Only **PAP** and **MS-CHAPv2** authentication protocols can be enabled. No EAP. 
 
## Debugging
It is almost impossible that I can debug a problem caused in any environments but my own. In a networking
app, there are many possible reasons to cause the problem and I cannot identify the real one unless the 
problem can be reproduced in my environment.

So it is strongly encouraged that you should debug by yourself. With `Select Cipher Suites` option, this client tries 
to use `TLS_RSA_WITH_AES_128_CBC_SHA` or `TLS_RSA_WITH_AES_256_CBC_SHA` as a cipher suite so that you 
can decrypt and investigate packets with software like WireShark. I think there can be a similar app for 
Android. Don't forget the great software, Android Studio and its emulator (v^ー°)

I don't have Windows Server OS. So I don't officially support accessing to it, but there is a
 successful case. See [this issue](https://github.com/kittoku/Open-SSTP-Client/issues/8#issuecomment-590241322).

## License
Licensed under MIT. Be sure you use this software at your own risk. 
