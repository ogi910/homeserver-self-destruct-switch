# setup.ps1 で加えた変更を元に戻します。途中で失敗しても、もう一度実行できます。
#Requires -Version 5.1

. (Join-Path $PSScriptRoot 'common.ps1')
Restart-AsAdminIfNeeded $PSCommandPath

function Uninstall-All {
    $state = Read-State
    if (-not $state) {
        Write-Host 'このアプリの設定は見つかりませんでした。'
        return
    }

    Write-Host 'スマホから停止するための設定を削除し、導入前の状態に戻します。'
    Write-Host "ユーザー「$UserName」と、その個人用フォルダーも削除します。"
    if (-not (Confirm-Yes '続けますか?')) { return }

    # 先に接続できなくしてから、ほかを片付ける
    if (Get-Service sshd -ErrorAction SilentlyContinue) {
        Write-Step 'sshd の設定'
        if (Test-Path -LiteralPath $SshdConfig) {
            Set-SshdConfig (Remove-ConfigBlock (Read-SshdConfig))
        }
        if ($state.HadSshd) {
            Set-Service sshd -StartupType $state.SshdStartType
            if ($state.SshdWasRunning) { Restart-Service sshd } else { Stop-Service sshd }
        } else {
            Set-Service sshd -StartupType Manual
            Stop-Service sshd
        }
    }

    Write-Step 'ファイアウォール'
    Get-NetFirewallRule -Name $RuleName -ErrorAction SilentlyContinue | Remove-NetFirewallRule
    if ($state.HadDefaultRule -and $state.DefaultRuleWasOn) {
        Get-NetFirewallRule -Name $DefaultRule -ErrorAction SilentlyContinue | Enable-NetFirewallRule
    }

    Write-Step "停止権限とユーザー $UserName"
    if ($state.UserSid) {
        # ユーザーより先に権限を消さないと、持ち主不明の割り当てが残る
        foreach ($right in $Rights) { [LsaRight]::Remove($state.UserSid, $right) }

        $userProfile = Get-CimInstance Win32_UserProfile -Filter "SID='$($state.UserSid)'"
        if ($userProfile) {
            try {
                $userProfile | Remove-CimInstance
            } catch {
                Write-Host "個人用フォルダーは使用中のため削除できませんでした。PC の再起動後に手動で削除してください: $($userProfile.LocalPath)" -ForegroundColor Yellow
            }
        }

        $user = Get-LocalUser -SID $state.UserSid -ErrorAction SilentlyContinue
        if ($user) { Remove-LocalUser -SID $state.UserSid }
    }
    if (Test-Path $HideKey) { Remove-ItemProperty -Path $HideKey -Name $UserName -ErrorAction SilentlyContinue }

    if (-not $state.HadSshd -and (Get-Service sshd -ErrorAction SilentlyContinue)) {
        Write-Step 'OpenSSH Server'
        Write-Host 'setup のときに追加したものです。ほかで使っていなければ削除できます。'
        if (Confirm-Yes 'OpenSSH Server も削除しますか?') {
            $result = Remove-WindowsCapability -Online -Name $Capability
            if ($result.RestartNeeded) { Write-Host '削除は PC の再起動後に完了します。' }
            Write-Host "設定と PC 側の鍵は $env:ProgramData\ssh に残ります。"
        } else {
            Write-Host 'OpenSSH Server を残しました。停止した状態で、自動では起動しません。'
        }
    }

    Set-Location $env:SystemRoot
    Remove-Item -LiteralPath $AppDir -Recurse -Force
    Write-Host "`n元に戻しました。スマホのアプリはアンインストールしてください。" -ForegroundColor Green
}

try {
    Uninstall-All
} catch {
    Write-Host "`n失敗しました: $($_.Exception.Message)" -ForegroundColor Red
    Write-Host "場所: $($_.InvocationInfo.ScriptLineNumber) 行目"
    Write-Host '原因を直してから、もう一度実行してください。'
}
Read-Host "`nEnter キーで閉じます" | Out-Null
