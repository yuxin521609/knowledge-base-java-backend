$ErrorActionPreference = 'Stop'

$projectRoot = Split-Path -Parent $PSScriptRoot
$jdkPath = 'D:\DevTools\Java\zulu21.54.201-ca-jdk21.0.13.1-win_x64'
$javaExecutable = Join-Path $jdkPath 'bin\java.exe'
if (-not (Test-Path -LiteralPath $javaExecutable)) {
    throw "JDK 21 not found: $javaExecutable"
}

function Test-LocalPort([int]$port) {
    $client = [System.Net.Sockets.TcpClient]::new()
    try {
        $client.Connect('127.0.0.1', $port)
        return $true
    } catch {
        return $false
    } finally {
        $client.Dispose()
    }
}

if (Test-LocalPort 8080) {
    throw 'Port 8080 is in use. Stop the running Java backend before starting another one.'
}

if (-not (Test-LocalPort 5433)) {
    $sshExecutable = Join-Path $env:WINDIR 'System32\OpenSSH\ssh.exe'
    $sshKey = Join-Path $env:USERPROFILE '.ssh\codex_knowledge_server'
    if (-not (Test-Path -LiteralPath $sshKey)) {
        throw "SSH key not found: $sshKey"
    }
    $sshArguments = @(
        '-i', "`"$sshKey`"", '-o', 'BatchMode=yes', '-o', 'ExitOnForwardFailure=yes',
        '-o', 'StrictHostKeyChecking=yes', '-N', '-L', '5433:127.0.0.1:5432',
        'root@120.46.206.202'
    )
    $tunnel = Start-Process -FilePath $sshExecutable -ArgumentList $sshArguments -WindowStyle Hidden -PassThru
    for ($attempt = 0; $attempt -lt 20 -and -not (Test-LocalPort 5433); $attempt++) {
        if ($tunnel.HasExited) { throw 'SSH tunnel exited before opening local port 5433.' }
        Start-Sleep -Milliseconds 500
    }
    if (-not (Test-LocalPort 5433)) { throw 'SSH tunnel did not open local port 5433.' }
}

$env:JAVA_HOME = $jdkPath
$env:Path = "$(Join-Path $jdkPath 'bin');$env:Path"
Set-Location -LiteralPath $projectRoot
Write-Host 'JDK 21 and database tunnel are ready.'
& mvn spring-boot:run
