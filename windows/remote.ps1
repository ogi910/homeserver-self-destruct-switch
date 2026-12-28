# Runs for every SSH login of the dedicated user. sshd (ForceCommand) starts this
# script instead of the command which the client asked for. ASCII only.

$request = [string]$env:SSH_ORIGINAL_COMMAND
$log = Join-Path $PSScriptRoot 'log\remote.log'

function Write-Log([string]$Text) {
    try {
        if ((Test-Path -LiteralPath $log) -and (Get-Item -LiteralPath $log).Length -gt 1MB) {
            Move-Item -LiteralPath $log -Destination "$log.old" -Force
        }
        Add-Content -LiteralPath $log -Value "$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss') $Text" -Encoding UTF8
        return $true
    } catch {
        return $false
    }
}

# The left side is what the Android app sends. It is only compared, never executed.
if ($request -ceq 'wall test') {
    if (Write-Log 'test') { 'test ok'; exit 0 }
    'cannot write the log'
    exit 1
}

if ($request -ceq 'shutdown -h +1') {
    & "$env:SystemRoot\System32\shutdown.exe" /s /t 60
    $code = $LASTEXITCODE
    [void](Write-Log "shutdown (exit code $code)")
    if ($code -eq 0) { 'shutdown in 60 seconds' }
    exit $code
}

[void](Write-Log 'denied')
'denied'
exit 1
