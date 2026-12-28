# スマホからこの PC を停止できるようにします。もう一度実行すると、スマホを追加できます。
#Requires -Version 5.1

. (Join-Path $PSScriptRoot 'common.ps1')
Restart-AsAdminIfNeeded $PSCommandPath

function Install-All {
    if ((Get-CimInstance Win32_ComputerSystem).PartOfDomain) {
        throw '会社や学校のドメインに参加している PC では使えません。'
    }

    Write-Host 'この PC をスマホから停止できるように設定します。'
    Write-Host '  - OpenSSH Server の追加と自動起動'
    Write-Host "  - 停止専用の一般ユーザー「$UserName」の作成と、停止権限の付与"
    Write-Host '  - sshd_config とファイアウォールの設定'
    Write-Host '元に戻すときは uninstall を実行します。'
    Write-Host '注意: 停止するとき、保存していないデータは失われます。' -ForegroundColor Yellow
    if (-not (Confirm-Yes '続けますか?')) { return }

    $key = Read-PhoneKey
    if (-not $key) { return }

    $state = Read-State
    $user = Get-LocalUser -Name $UserName -ErrorAction SilentlyContinue

    if (-not $state) {
        if ($user) {
            if ((Get-UserGroupSid) -contains 'S-1-5-32-544') { throw "$UserName は管理者として既に使われています。" }

            Write-Host "`nユーザー「$UserName」が既にあります。" -ForegroundColor Yellow
            Write-Host 'このアプリ用に使うと、パスワードが変更され、uninstall のときにユーザーが削除されます。'
            if (-not (Confirm-Yes 'このユーザーを使いますか?')) { return }
        }

        if ((Test-Path -LiteralPath $AppDir) -and (Get-ChildItem -LiteralPath $AppDir -Force)) {
            throw "$AppDir に、このアプリの記録がないファイルがあります。中を確認し、不要なら削除してからやり直してください。"
        }
    }

    Write-Step 'フォルダーの準備'
    New-Item -ItemType Directory -Path $AppDir -Force | Out-Null
    if ((Get-Item -LiteralPath $AppDir).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw "$AppDir がリンクになっているため中止しました。"
    }
    # 一般ユーザーが中身を書き換えられないようにする (Administrators と SYSTEM だけが変更可)
    Invoke-Icacls $AppDir /setowner '*S-1-5-32-544' /T /C
    Invoke-Icacls $AppDir /inheritance:r /grant:r '*S-1-5-32-544:(OI)(CI)F' '*S-1-5-18:(OI)(CI)F' '*S-1-5-32-545:(OI)(CI)RX'

    if (-not $state) {
        $service = Get-Service sshd -ErrorAction SilentlyContinue
        $rule = Get-NetFirewallRule -Name $DefaultRule -ErrorAction SilentlyContinue
        $state = [pscustomobject]@{
            HadSshd         = [bool]$service
            SshdStartType   = if ($service) { [string]$service.StartType } else { '' }
            SshdWasRunning  = [bool]($service -and $service.Status -eq 'Running')
            HadDefaultRule  = [bool]$rule
            DefaultRuleWasOn = [bool]($rule -and [string]$rule.Enabled -eq 'True')
            OnlyThisUser    = $false
            UserSid         = ''
        }
        Save-State $state
    }

    Write-Step 'OpenSSH Server'
    if (Get-Service sshd -ErrorAction SilentlyContinue) {
        Write-Host '導入済みです。'
    } else {
        Write-Host 'Windows Update から追加します。数分かかることがあります。'
        $result = Add-WindowsCapability -Online -Name $Capability
        if ($result.RestartNeeded) { throw 'PC を再起動してから、もう一度 setup を実行してください。' }
    }
    # 初回の起動で sshd_config と PC 側の鍵が作られる
    Start-Service sshd
    if (-not (Test-Path -LiteralPath $SshdConfig)) { throw "$SshdConfig が見つかりません。" }

    Write-Step "停止専用ユーザー $UserName"
    $password = New-RandomPassword
    if ($user) {
        Set-LocalUser -Name $UserName -Password $password -PasswordNeverExpires $true
        Enable-LocalUser -Name $UserName
    } else {
        New-LocalUser -Name $UserName -Password $password -PasswordNeverExpires -AccountNeverExpires `
            -UserMayNotChangePassword -Description 'Remote shutdown only' | Out-Null
    }
    $sid = (Get-LocalUser -Name $UserName).SID.Value
    $state.UserSid = $sid
    Save-State $state

    if ((Get-UserGroupSid) -notcontains 'S-1-5-32-545') { Add-LocalGroupMember -SID 'S-1-5-32-545' -Member $UserName }
    foreach ($right in $Rights) { [LsaRight]::Add($sid, $right) }

    # サインイン画面に表示しない
    if (-not (Test-Path $HideKey)) { New-Item -Path $HideKey -Force | Out-Null }
    New-ItemProperty -Path $HideKey -Name $UserName -Value 0 -PropertyType DWord -Force | Out-Null

    Write-Step '実行できる操作と鍵の登録'
    foreach ($name in 'remote.ps1', 'common.ps1', 'uninstall.ps1', 'uninstall.cmd') {
        $source = Join-Path $PSScriptRoot $name
        $target = Join-Path $AppDir $name
        if ($source -ne $target) { [IO.File]::WriteAllBytes($target, [IO.File]::ReadAllBytes($source)) }
    }
    New-Item -ItemType Directory -Path $LogDir -Force | Out-Null
    Invoke-Icacls $LogDir /grant:r "*${sid}:(OI)(CI)M"

    $keys = @()
    if (Test-Path -LiteralPath $KeysFile) { $keys = @([IO.File]::ReadAllLines($KeysFile) | Where-Object { $_ }) }
    if ($keys -cnotcontains "restrict $key") { $keys += "restrict $key" }
    [IO.File]::WriteAllText($KeysFile, (($keys -join "`n") + "`n"), (New-Object Text.UTF8Encoding($false)))
    Invoke-Icacls $KeysFile /setowner '*S-1-5-32-544'  # sshd は所有者も確認する
    Write-Host "登録済みのスマホ: $($keys.Count) 台"

    Write-Step 'sshd の設定'
    $config = Read-SshdConfig
    $original = Remove-ConfigBlock $config
    if (-not (Test-Path -LiteralPath (Join-Path $AppDir 'sshd_config.before'))) {
        [IO.File]::WriteAllText((Join-Path $AppDir 'sshd_config.before'), $original, $Latin1)
    }

    if ((Get-ActiveSetting $original '(?:DenyUsers|DenyGroups|AllowGroups)').Count -gt 0) {
        Write-Host "sshd_config に接続の制限があります。$UserName が拒否される場合は見直してください。" -ForegroundColor Yellow
    }
    if ((Get-ActiveSetting $original 'AllowUsers').Count -gt 0) {
        $state.OnlyThisUser = $true  # 既存の AllowUsers に専用ユーザーを加えるだけになる
    } elseif (-not $state.HadSshd) {
        $state.OnlyThisUser = $true  # ほかの Windows ユーザーのパスワードで入れないようにする
    } elseif (-not $state.OnlyThisUser) {
        Write-Host 'OpenSSH Server はこの設定の前から入っていました。'
        Write-Host 'ほかの用途で SSH を使っていなければ、このアプリ専用にする方が安全です。'
        $state.OnlyThisUser = Confirm-Yes "SSH で接続できるユーザーを $UserName だけにしますか?"
    }
    Save-State $state

    $powershell = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
    $command = "$powershell -NoProfile -NonInteractive -InputFormat None -ExecutionPolicy Bypass -File $AppDir\remote.ps1"
    Set-SshdConfig (Add-ConfigBlock $config $UserName $command $state.OnlyThisUser)
    Set-Service sshd -StartupType Automatic
    Restart-Service sshd

    Write-Step 'ファイアウォール'
    $port = @(Get-ActiveSetting $original 'Port') + '22' | Select-Object -First 1
    Get-NetFirewallRule -Name $RuleName -ErrorAction SilentlyContinue | Remove-NetFirewallRule
    New-NetFirewallRule -Name $RuleName -DisplayName "$AppId (SSH)" -Direction Inbound -Action Allow `
        -Protocol TCP -LocalPort $port -RemoteAddress LocalSubnet -Profile Private | Out-Null
    # 追加した OpenSSH に付いてくる、範囲の広い許可は使わない
    if (-not $state.HadSshd) {
        Get-NetFirewallRule -Name $DefaultRule -ErrorAction SilentlyContinue | Disable-NetFirewallRule
    }
    Write-Host "ポート $port への接続を、同じネットワークの機器にだけ許可しました。"

    foreach ($network in Get-NetConnectionProfile | Where-Object { $_.NetworkCategory -eq 'Public' }) {
        Write-Host "「$($network.InterfaceAlias)」はパブリック ネットワークのため、許可の対象外です。" -ForegroundColor Yellow
        Write-Host '自宅のネットワークなら、Windows の設定でプライベートに変えてください。'
    }

    Show-Result $port
}

function Read-PhoneKey {
    Write-Host "`nスマホのアプリで「Server Kill Switch の登録用公開鍵をコピー」を押し、"
    Write-Host 'コピーした文字列を PC に送って、ここに貼り付けてください。'

    while ($true) {
        $line = Read-Host '貼り付け (空のまま Enter で中止)'
        if (-not $line.Trim()) { return $null }

        $key = Get-PublicKey $line
        if (-not $key) {
            Write-Host '公開鍵を読み取れません。途中で切れたり改行が入ったりしていないか確認してください。' -ForegroundColor Yellow
            continue
        }
        if ($line.Contains('wall test') -and -not $line.Contains('shutdown')) {
            Write-Host 'これは「テストのみ許可」の行ですが、Windows では停止も許可されます。' -ForegroundColor Yellow
            if (-not (Confirm-Yes '停止も許可しますか?')) { return $null }
        }
        return $key
    }
}

# Get-LocalGroupMember は、削除済みユーザーが残るグループで失敗するため使わない
function Get-UserGroupSid {
    $groups = ([ADSI]"WinNT://$env:COMPUTERNAME/$UserName,user").Groups()
    return @($groups | ForEach-Object {
        $bytes = [byte[]]([ADSI]$_).objectSid.Value
        (New-Object Security.Principal.SecurityIdentifier($bytes, 0)).Value
    })
}

function New-RandomPassword {
    $bytes = New-Object byte[] 32
    $random = [Security.Cryptography.RandomNumberGenerator]::Create()
    $random.GetBytes($bytes)
    $random.Dispose()
    # 複雑さの条件を満たすため、4種類の文字を必ず含める。鍵で接続するので、表示も保存もしない。
    return ConvertTo-SecureString ('aA1!' + [Convert]::ToBase64String($bytes)) -AsPlainText -Force
}

function Invoke-Icacls {
    $output = & "$env:SystemRoot\System32\icacls.exe" @args
    if ($LASTEXITCODE -ne 0) { throw "アクセス権を設定できませんでした。`n$($output -join "`n")" }
}

function Show-Result([string]$Port) {
    $keygen = Join-Path (Get-SshdFolder) 'ssh-keygen.exe'

    $service = Get-Service sshd
    if ($service.Status -ne 'Running' -or [string]$service.StartType -ne 'Automatic') {
        throw "sshd が動いていないか、自動起動になっていません ($($service.Status) / $($service.StartType))。"
    }

    Write-Host "`n完了しました。" -ForegroundColor Green
    Write-Host '  - スマホの公開鍵は登録済みです (.ssh フォルダーを作る必要はありません)'
    Write-Host '  - sshd は動作中で、PC の起動時に自動で始まります'
    Write-Host "`nアプリの「3. 停止するサーバの設定」に、次の内容を入力してください。"
    Write-Host "`nサーバのIPアドレス (今使っているネットワークのもの)"
    Get-NetIPAddress -AddressFamily IPv4 -AddressState Preferred |
        Where-Object { $_.IPAddress -notmatch '^(127|169\.254)\.' } |
        ForEach-Object { Write-Host "  $($_.IPAddress)  ($($_.InterfaceAlias))" }
    Write-Host "サーバのユーザー名`n  $UserName"
    Write-Host "ポート番号`n  $Port"
    Write-Host '指紋 (初回の接続テストで、スマホの表示がこの中のどれかと同じか確認)'
    Get-ChildItem (Join-Path $env:ProgramData 'ssh\ssh_host_*_key.pub') | ForEach-Object {
        Write-Host "  $(& $keygen -l -E sha256 -f $_.FullName)"
    }
    Write-Host "`n続きは説明書の「4. 接続テスト」へ進んでください。"
    Write-Host 'ルーターのポートは開けないでください。接続は VPN 経由だけで行います。' -ForegroundColor Yellow
}

try {
    Install-All
} catch {
    Write-Host "`n失敗しました: $($_.Exception.Message)" -ForegroundColor Red
    Write-Host "場所: $($_.InvocationInfo.ScriptLineNumber) 行目"
    if (Test-Path -LiteralPath $StateFile) {
        Write-Host '途中までの変更は uninstall で元に戻せます。'
    }
}
Read-Host "`nEnter キーで閉じます" | Out-Null
