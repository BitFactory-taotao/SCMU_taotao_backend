#requires -Version 7.2
[CmdletBinding()]
param(
    [switch]$PromptForCredentials,
    [switch]$LocalOnly
)

$ErrorActionPreference = 'Stop'
$projectDirectory = Split-Path -Parent $PSScriptRoot
$jar = Join-Path $projectDirectory 'target/SCMU_taotao-0.0.1-SNAPSHOT.jar'
$origin = 'http://127.0.0.1:8080'
$apiPath = '/api/v1/campus-taotao'
$readinessUrl = "$origin$apiPath/goods?page=1&size=1"

if (-not (Test-Path -LiteralPath $jar -PathType Leaf)) {
    throw '找不到项目 JAR。请先在项目根目录运行 mvn package -DskipTests。'
}

if (-not $env:JAVA_HOME) {
    throw '请把 JAVA_HOME 指向项目使用的 JDK。'
}
$java = Join-Path $env:JAVA_HOME 'bin/java.exe'
if (-not (Test-Path -LiteralPath $java -PathType Leaf)) {
    throw 'JAVA_HOME 下找不到 bin/java.exe。'
}
if (-not $LocalOnly) {
    $ngrok = Join-Path $projectDirectory 'target/ngrok-agent/ngrok.exe'
    if (-not (Test-Path -LiteralPath $ngrok -PathType Leaf)) {
        $ngrok = (Get-Command ngrok.exe -CommandType Application -ErrorAction SilentlyContinue).Source
    }
    if (-not $ngrok) {
        throw '找不到 ngrok.exe。请安装 Windows 版 ngrok，或将其放到 target/ngrok-agent。'
    }
}

$requiredCredentials = [ordered]@{
    DB_PASSWORD = 'MySQL 密码'
    REDIS_PASSWORD = 'Redis 密码'
    ALI_ACCESS_KEY = 'OSS AccessKey ID'
    ALI_SECRET_KEY = 'OSS AccessKey Secret'
}
$missingCredentials = @($requiredCredentials.Keys | Where-Object {
    [string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($_))
})
if ($missingCredentials.Count -gt 0 -and -not $PromptForCredentials) {
    throw "缺少环境变量 $($missingCredentials -join ', ')。可加 -PromptForCredentials 在终端隐藏输入。"
}
$originalNgrokToken = $env:NGROK_AUTHTOKEN
if (-not $LocalOnly -and -not $originalNgrokToken -and -not $PromptForCredentials) {
    throw '缺少 NGROK_AUTHTOKEN。可加 -PromptForCredentials 在终端隐藏输入。'
}

$portProbe = [Net.Sockets.TcpClient]::new()
try {
    $portInUse = $portProbe.ConnectAsync('127.0.0.1', 8080).Wait(1500) -and $portProbe.Connected
} catch [AggregateException] {
    $portInUse = $false
} finally {
    $portProbe.Dispose()
}
if ($portInUse) {
    throw '本机 8080 已被占用。请先确认并关闭占用该端口的进程。'
}

$app = $null
$originalEnvironment = @{}
$ngrokToken = $originalNgrokToken
try {
    foreach ($name in $missingCredentials) {
        $originalEnvironment[$name] = [Environment]::GetEnvironmentVariable($name)
        $value = Read-Host -MaskInput $requiredCredentials[$name]
        if ([string]::IsNullOrWhiteSpace($value)) {
            throw "$($requiredCredentials[$name])不能为空。"
        }
        [Environment]::SetEnvironmentVariable($name, $value)
        $value = $null
    }
    if (-not $LocalOnly -and -not $ngrokToken) {
        $ngrokToken = Read-Host -MaskInput 'ngrok Authtoken'
        if ([string]::IsNullOrWhiteSpace($ngrokToken)) {
            throw 'ngrok Authtoken 不能为空。'
        }
    }

    $logDirectory = Join-Path $projectDirectory "target/public-tunnel-$(Get-Date -Format 'yyyyMMdd-HHmmss-fff')-$PID"
    New-Item -Path $logDirectory -ItemType Directory | Out-Null
    $javaArguments = @(
        '-jar', ('"{0}"' -f $jar)
        '--server.address=127.0.0.1'
        '--server.port=8080'
        "--spring.mvc.servlet.path=$apiPath"
        '--spring.profiles.active=public-tunnel'
        '--spring.profiles.include='
        '--app.auth.demo-mode=false'
        '--logging.level.com.bit.scmu_taotao=WARN'
        '--mybatis-plus.configuration.log-impl=org.apache.ibatis.logging.nologging.NoLoggingImpl'
    )
    $app = Start-Process -FilePath $java -ArgumentList $javaArguments -WorkingDirectory $projectDirectory `
        -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $logDirectory 'app.log') `
        -RedirectStandardError (Join-Path $logDirectory 'app-error.log')

    $deadline = (Get-Date).AddSeconds(75)
    $ready = $false
    while (-not $app.HasExited -and (Get-Date) -lt $deadline) {
        try {
            $response = Invoke-RestMethod -Uri $readinessUrl -NoProxy -TimeoutSec 3
            if ($response.code -eq 200) {
                $ready = $true
                break
            }
        } catch {
            # 应用启动期间连接尚未建立。
        }
        Start-Sleep -Seconds 1
    }
    if (-not $ready) {
        throw "本机商品 API 未通过就绪检查。应用日志位于 $logDirectory。"
    }

    if ($LocalOnly) {
        Write-Host "本机商品 API 已就绪。地址为 $origin$apiPath，按 Ctrl+C 停止后端。"
        Wait-Process -InputObject $app
        return
    }

    foreach ($name in $requiredCredentials.Keys) {
        if (-not $originalEnvironment.ContainsKey($name)) {
            $originalEnvironment[$name] = [Environment]::GetEnvironmentVariable($name)
        }
        [Environment]::SetEnvironmentVariable($name, $null)
    }
    $env:NGROK_AUTHTOKEN = $ngrokToken
    $endpointFile = Join-Path $logDirectory 'endpoint.txt'
    Write-Host "本机商品 API 已就绪。前端 API 路径为 $apiPath，按 Ctrl+C 关闭隧道和本次启动的后端。"
    & $ngrok http $origin '--inspect=false' '--log=stdout' '--log-format=logfmt' 2>&1 | ForEach-Object {
        $line = "$_".Replace($ngrokToken, '[已隐藏]')
        if ($line -match 'msg="started tunnel".*\burl=(https://[a-z0-9.-]+)') {
            $publicApi = "$($Matches[1])$apiPath"
            Set-Content -LiteralPath $endpointFile -Value $publicApi
            Write-Host "公网 API 地址为 $publicApi"
        }
        Write-Host $line
    }
    if ($LASTEXITCODE -ne 0) {
        throw "ngrok 退出，退出码 $LASTEXITCODE。"
    }
} finally {
    $env:NGROK_AUTHTOKEN = $originalNgrokToken
    foreach ($name in $originalEnvironment.Keys) {
        [Environment]::SetEnvironmentVariable($name, $originalEnvironment[$name])
    }
    if ($app -and -not $app.HasExited) {
        Stop-Process -InputObject $app -ErrorAction SilentlyContinue
    }
}
