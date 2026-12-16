param([switch]$SiteOnly, [switch]$CheckOnly)

$ErrorActionPreference = 'Stop'
$projectDirectory = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$utf8 = New-Object Text.UTF8Encoding($false)

function Get-LauncherResponse([string]$Arguments) {
    $settings = New-Object Diagnostics.ProcessStartInfo
    $settings.FileName = 'wsl.exe'
    $settings.Arguments = "-d Ubuntu -u root -- python3 $Arguments"
    $settings.WorkingDirectory = $projectDirectory
    $settings.UseShellExecute = $false
    $settings.CreateNoWindow = $true
    $settings.RedirectStandardOutput = $true
    $settings.RedirectStandardError = $true
    $settings.StandardOutputEncoding = $utf8
    $settings.StandardErrorEncoding = $utf8
    $process = [Diagnostics.Process]::Start($settings)
    try {
        $out = $process.StandardOutput.ReadToEndAsync()
        $err = $process.StandardError.ReadToEndAsync()
        if (!$process.WaitForExit(30000)) { throw '관리 서비스 연결 시간이 초과되었습니다.' }
        if ($process.ExitCode -ne 0) { throw $err.GetAwaiter().GetResult().Trim() }
        return (ConvertFrom-Json -InputObject $out.GetAwaiter().GetResult())
    } finally {
        $process.Dispose()
    }
}

try {
    if ($SiteOnly) {
        $site = Get-LauncherResponse 'scripts/site_manager.py address cinema'
        if ($site.url -notmatch '^http://127\.0\.0\.1:\d{1,5}$') { throw '잘못된 영화관 주소입니다.' }
        $ready = Invoke-RestMethod -Uri "$($site.url)/api/ready" -TimeoutSec 4
        if (!$ready.ready -or $ready.slug -ne 'cinema') { throw '영화관이 준비되지 않았습니다.' }
        if ($CheckOnly) { Write-Output $site.url } else { Start-Process "$($site.url)/" }
    } else {
        # The WSL process owns the loopback listener. Repeated launches reuse it.
        Start-Process -FilePath 'wsl.exe' -WorkingDirectory $projectDirectory -WindowStyle Hidden -ArgumentList @(
            '-d', 'Ubuntu', '-u', 'root', '--', 'python3', 'scripts/admin_web.py', 'serve'
        )
        $console = Get-LauncherResponse 'scripts/admin_web.py open'
        if ($console.url -notmatch '^http://127\.0\.0\.1:\d{1,5}/#[a-zA-Z0-9_-]{43}$') {
            throw '관리 콘솔 주소를 확인하지 못했습니다.'
        }
        if ($CheckOnly) {
            $address = $console.url.Split('#')[0]
            $response = Invoke-WebRequest -UseBasicParsing -Uri $address -TimeoutSec 8
            if ($response.StatusCode -ne 200) { throw '관리 콘솔이 응답하지 않습니다.' }
            Write-Output $address
        } else {
            Start-Process $console.url
        }
    }
} catch {
    if ($SiteOnly) {
        Write-Host '먼저 [관리자로 실행.cmd]에서 영화관 상태가 정상인지 확인해 주세요.' -ForegroundColor Yellow
    } else {
        Write-Host '관리 콘솔을 열 수 없습니다. WSL Ubuntu 상태를 확인해 주세요.' -ForegroundColor Yellow
        Write-Host $_.Exception.Message
    }
    exit 1
}
