# setup.ps1 と uninstall.ps1 が共通で使う処理です。単体では実行しません。

$ErrorActionPreference = 'Stop'

$AppId       = 'homeserver-self-destruct-switch'
$AppDir      = Join-Path $env:ProgramData $AppId
$LogDir      = Join-Path $AppDir 'log'
$StateFile   = Join-Path $AppDir 'state.json'
$KeysFile    = Join-Path $AppDir 'authorized_keys'
$SshdConfig  = Join-Path $env:ProgramData 'ssh\sshd_config'
$UserName    = 'sshstop'
$RuleName    = "$AppId-ssh-in"
$DefaultRule = 'OpenSSH-Server-In-TCP'
$Capability  = 'OpenSSH.Server~~~~0.0.1.0'
$HideKey     = 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\Winlogon\SpecialAccounts\UserList'
$Rights      = @('SeRemoteShutdownPrivilege', 'SeShutdownPrivilege')

function Write-Step([string]$Text) { Write-Host "`n== $Text" -ForegroundColor Cyan }

function Confirm-Yes([string]$Question) {
    return (Read-Host "$Question [y/N]") -match '^\s*[yY]'
}

# 管理者の Windows PowerShell 5.1 で動いていなければ開き直す
function Restart-AsAdminIfNeeded([string]$ScriptPath) {
    $principal = New-Object Security.Principal.WindowsPrincipal([Security.Principal.WindowsIdentity]::GetCurrent())
    $isAdmin = $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
    if ($isAdmin -and $PSVersionTable.PSVersion.Major -eq 5) { return }

    $exe = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
    try {
        Start-Process $exe -Verb RunAs -ArgumentList "-NoProfile -ExecutionPolicy Bypass -File `"$ScriptPath`""
    } catch {
        Write-Host '管理者として実行する許可が必要です。もう一度実行し、確認画面で「はい」を選んでください。' -ForegroundColor Yellow
        Read-Host 'Enter キーで閉じます' | Out-Null
    }
    exit
}

# ---- 状態の記録 (導入前の状態に戻すために使う) ----

function Save-State($State) {
    [IO.File]::WriteAllText($StateFile, ($State | ConvertTo-Json), (New-Object Text.UTF8Encoding($false)))
}

function Read-State {
    if (-not (Test-Path -LiteralPath $StateFile)) { return $null }
    return [IO.File]::ReadAllText($StateFile) | ConvertFrom-Json
}

# ---- sshd_config ----
# 全体設定は最初の Match より前、専用ユーザーの設定は末尾に置く必要があるため、2か所に分ける。

$BeginMark = "# BEGIN $AppId"
$EndMark   = "# END $AppId"

function Remove-ConfigBlock([string]$Text) {
    $pattern = '(?ms)^' + [regex]::Escape($BeginMark) + '\r?$.*?^' + [regex]::Escape($EndMark) + '[^\S\n]*(?:\n|\z)'
    return [regex]::Replace($Text, $pattern, '')
}

function Add-ConfigBlock([string]$Text, [string]$User, [string]$Command, [bool]$AllowOnlyThisUser) {
    $body = Remove-ConfigBlock $Text
    if ($body -and -not $body.EndsWith("`n")) { $body += "`r`n" }

    $top = ''
    if ($AllowOnlyThisUser) {
        $top = @($BeginMark, "AllowUsers $User", $EndMark, '') -join "`r`n"
    }

    $bottom = @(
        $BeginMark
        "Match User $User"
        "    AuthorizedKeysFile __PROGRAMDATA__/$AppId/authorized_keys"
        '    AuthenticationMethods publickey'
        '    PasswordAuthentication no'
        '    AllowTcpForwarding no'
        '    AllowAgentForwarding no'
        '    PermitTTY no'
        "    ForceCommand $Command"
        'Match all'
        $EndMark
        ''
    ) -join "`r`n"

    return $top + $body + $bottom
}

# 最初の Match より前 (全体設定) だけを見る
function Get-ActiveSetting([string]$Text, [string]$Keyword) {
    $global = [regex]::Split($Text, '(?im)^[^\S\n]*Match[^\S\n]')[0]
    return @([regex]::Matches($global, "(?im)^[^\S\n]*$Keyword[^\S\n]+([^\r\n#]+)") | ForEach-Object { $_.Groups[1].Value.Trim() })
}

# 既存のコメントの文字コードが何であっても壊さないよう、1バイト = 1文字として扱う
$Latin1 = [Text.Encoding]::GetEncoding(28591)
function Read-SshdConfig { return $Latin1.GetString([IO.File]::ReadAllBytes($SshdConfig)) }
function Write-SshdConfig([string]$Text) { [IO.File]::WriteAllBytes($SshdConfig, $Latin1.GetBytes($Text)) }

# 書き込み、文法を確認し、だめなら元に戻す
function Set-SshdConfig([string]$Text) {
    $before = Read-SshdConfig
    if ($before -ceq $Text) { return }

    Write-SshdConfig $Text

    $sshd = Join-Path (Get-SshdFolder) 'sshd.exe'
    $ErrorActionPreference = 'Continue'
    $output = & $sshd -t -f $SshdConfig 2>&1 | Out-String
    $code = $LASTEXITCODE
    $ErrorActionPreference = 'Stop'

    if ($code -ne 0) {
        Write-SshdConfig $before
        throw "sshd_config の確認でエラーになったため、元に戻しました。`n$output"
    }
}

function Get-SshdFolder {
    $path = (Get-CimInstance Win32_Service -Filter "Name='sshd'").PathName
    if ($path -match '^\s*"([^"]+)"' -or $path -match '^\s*(.+?\.exe)') { return Split-Path $Matches[1] }
    throw 'sshd.exe の場所が分かりません。'
}

# ---- ユーザー権利の割り当て (secpol.msc がない Home でも使える API) ----

Add-Type -TypeDefinition @'
using System;
using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Security.Principal;

public static class LsaRight {
  [StructLayout(LayoutKind.Sequential)]
  struct US { public ushort Length; public ushort MaximumLength; public IntPtr Buffer; }
  [StructLayout(LayoutKind.Sequential)]
  struct OA { public int Length; public IntPtr Root; public IntPtr Name; public uint Attributes; public IntPtr Sd; public IntPtr Qos; }

  [DllImport("advapi32.dll")] static extern uint LsaOpenPolicy(IntPtr system, ref OA oa, uint access, out IntPtr policy);
  [DllImport("advapi32.dll")] static extern uint LsaAddAccountRights(IntPtr policy, byte[] sid, US[] rights, uint count);
  [DllImport("advapi32.dll")] static extern uint LsaRemoveAccountRights(IntPtr policy, byte[] sid, [MarshalAs(UnmanagedType.U1)] bool all, US[] rights, uint count);
  [DllImport("advapi32.dll")] static extern uint LsaClose(IntPtr policy);
  [DllImport("advapi32.dll")] static extern int LsaNtStatusToWinError(uint status);

  const uint NOT_FOUND = 0xC0000034;

  public static void Add(string sid, string right) { Change(sid, right, true); }
  public static void Remove(string sid, string right) { Change(sid, right, false); }

  static void Change(string sidText, string right, bool add) {
    var sid = new SecurityIdentifier(sidText);
    var bytes = new byte[sid.BinaryLength];
    sid.GetBinaryForm(bytes, 0);

    var oa = new OA();
    oa.Length = Marshal.SizeOf(typeof(OA));
    IntPtr policy;
    Check(LsaOpenPolicy(IntPtr.Zero, ref oa, 0x810, out policy));

    var rights = new US[1];
    rights[0].Buffer = Marshal.StringToHGlobalUni(right);
    rights[0].Length = (ushort)(right.Length * 2);
    rights[0].MaximumLength = (ushort)(right.Length * 2 + 2);
    try {
      uint status = add
        ? LsaAddAccountRights(policy, bytes, rights, 1)
        : LsaRemoveAccountRights(policy, bytes, false, rights, 1);
      if (!add && status == NOT_FOUND) return;
      Check(status);
    } finally {
      Marshal.FreeHGlobal(rights[0].Buffer);
      LsaClose(policy);
    }
  }

  static void Check(uint status) {
    if (status != 0) throw new Win32Exception(LsaNtStatusToWinError(status));
  }
}
'@

# ---- 公開鍵 ----
# アプリがコピーする行 (Linux 用の command="..." 付き) からも、鍵の部分だけを取り出す。

function Get-PublicKey([string]$Line) {
    $found = [regex]::Matches($Line, '(?:^|\s)(ecdsa-sha2-nistp(?:256|384|521)|ssh-ed25519|ssh-rsa)\s+([A-Za-z0-9+/]+={0,2})(?=\s|$)')
    if ($found.Count -ne 1) { return $null }

    $type = $found[0].Groups[1].Value
    $blob = $found[0].Groups[2].Value
    try { $bytes = [Convert]::FromBase64String($blob) } catch { return $null }

    # 先頭には鍵の種類が入っている。途中で切れた貼り付けも、長さをたどって見つける。
    $offset = 0
    $first = $null
    while ($offset -lt $bytes.Length) {
        if ($offset + 4 -gt $bytes.Length) { return $null }
        $size = [long]$bytes[$offset] * 16777216 + [long]$bytes[$offset + 1] * 65536 + [long]$bytes[$offset + 2] * 256 + $bytes[$offset + 3]
        $offset += 4
        if ($offset + $size -gt $bytes.Length) { return $null }
        if ($null -eq $first) { $first = [Text.Encoding]::ASCII.GetString($bytes, $offset, $size) }
        $offset += $size
    }
    if ($first -cne $type) { return $null }

    return "$type $blob"
}
