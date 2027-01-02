package kittoku.osc.remote


// This file must not depend on Android so that it can be tested on a plain JVM.

/** What happened and what to do, in words for people who do not know VPN or SSH well. */
internal data class RemoteGuide(val title: String, val advice: String)

internal const val VPN_ERROR_UNKNOWN_HOST = "OSC: ERR_UNKNOWN_HOST"
internal const val VPN_ERROR_NO_CONNECTION = "OSC: ERR_NO_CONNECTION"

/** [error] is "place: reason" given by the VPN client, or null if it gave nothing. */
internal fun explainVpnError(error: String?): RemoteGuide {
    val place = error.orEmpty().substringBefore(": ")
    val reason = error.orEmpty().substringAfter(": ", "")

    return when {
        error == VPN_ERROR_UNKNOWN_HOST -> RemoteGuide(
            "VPNの接続先が見つかりません",
            "「VPNの接続先」の入力に誤りがないかと、スマホがインターネットにつながっているかを確認してください。"
        )

        error == VPN_ERROR_NO_CONNECTION -> RemoteGuide(
            "VPNの接続先に接続できません",
            "スマホがインターネットにつながっているかと、「VPNの接続先」が正しいかを確認してください。"
        )

        place in setOf("PAP", "CHAP", "MSCHAPV2", "EAP", "LCP_AUTH") -> RemoteGuide(
            "VPNにログインできませんでした",
            "VPNのユーザー名とパスワードを確認してください。ユーザー名には「@仮想HUB名」も必要です。"
        )

        place.startsWith("IPCP") -> RemoteGuide(
            "VPNの中で使うIPアドレスが割り当てられませんでした",
            "VPNにはログインできています。VPNサーバの仮想HUBで、SecureNATの「仮想DHCPサーバー機能」が有効か確認してください。"
        )

        place.startsWith("CERT") || (place == "SSL" && reason == "ERR_VERIFICATION_FAILED") -> RemoteGuide(
            "VPNの接続先が本物か確認できませんでした",
            "「VPNの接続先」の入力に誤りがないか確認してください。公共のWi-Fiを使っている場合は、モバイル通信に切り替えてください。"
        )

        place in setOf("SSL", "SSTP_REQUEST", "SSTP_CONTROL", "SSTP_HASH") -> RemoteGuide(
            "VPNサーバが応答しませんでした",
            "自宅のPCの電源が入っているか、VPN Server が動いているかを確認してください。すでに停止している可能性もあります。"
        )

        else -> RemoteGuide(
            "VPNに接続できませんでした",
            "VPNの設定と、スマホがインターネットにつながっているかを確認し、もう一度試してください。"
        )
    }
}

internal val SERVER_NOT_FOUND = RemoteGuide(
    "停止するサーバが見つかりません",
    "VPNには接続できています。「サーバのIPアドレス」が正しいか、サーバの電源が入っているか、SSH（sshd）が動いているかを確認してください。"
)

/** For everything but a success. */
internal fun explainSshResult(result: SshResult): RemoteGuide {
    return when (result) {
        is SshResult.Completed -> RemoteGuide(
            "サーバが指示を受け付けませんでした",
            "ログインはできましたが、サーバ側で処理できませんでした。サーバの登録（Windowsは setup.cmd、Ubuntuは setup.sh）をやり直してください。"
        )

        is SshResult.HostKeyRejected -> if (result.isChanged) {
            RemoteGuide(
                "前回とは違うサーバにつながりました",
                "安全のため中止しました。IPアドレスが正しいか確認してください。サーバを入れ替えた場合だけ、下の「保存した指紋を削除する」を押してから、もう一度試してください。"
            )
        } else {
            RemoteGuide(
                "指紋の確認が済んでいないため中止しました",
                "もう一度「接続テスト」を押し、表示された指紋がサーバ側のものと同じなら「同じ」を選んでください。"
            )
        }

        is SshResult.NotSent -> if (result.reason.contains("auth", ignoreCase = true)) {
            RemoteGuide(
                "サーバにログインできませんでした",
                "「サーバのユーザー名」が正しいか、登録用公開鍵がサーバに登録されているかを確認してください。"
            )
        } else {
            RemoteGuide(
                "サーバとの通信に失敗しました",
                "指示は送られていません。「ポート番号」が正しいかを確認し、もう一度試してください。"
            )
        }

        is SshResult.Unknown -> RemoteGuide(
            "結果を確認できませんでした",
            "指示は送りましたが、サーバからの応答を受け取れませんでした。もう一度送る前に、サーバの状態を確認してください。"
        )
    }
}

internal enum class SetupStep { REGISTER, VPN, SERVER }

/** The names of required settings which are still missing or wrong. Finished steps are left out. */
internal fun findMissingSettings(
    hasKey: Boolean,
    vpnHost: String,
    vpnUser: String,
    vpnPassword: String,
    host: String,
    user: String,
    port: String,
): Map<SetupStep, List<String>> {
    return mapOf(
        SetupStep.REGISTER to listOfNotNull(
            "登録用公開鍵のコピー".takeIf { !hasKey },
        ),
        SetupStep.VPN to listOfNotNull(
            "接続先".takeIf { vpnHost.isBlank() },
            "ユーザー名".takeIf { vpnUser.isBlank() },
            "パスワード".takeIf { vpnPassword.isEmpty() },
        ),
        SetupStep.SERVER to listOfNotNull(
            "IPアドレス".takeIf { host.isBlank() },
            "ユーザー名".takeIf { user.isBlank() },
            "ポート番号（1～65535）".takeIf { port.trim().toIntOrNull() !in 1..65535 },
        ),
    ).filterValues { it.isNotEmpty() }
}
