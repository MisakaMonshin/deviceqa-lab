# DeviceQA-Lab 一键自动化验证脚本（JUnit 5 + 实库 pytest + 真实汇总报告）
param(
    [string]$BaseUrl = 'http://127.0.0.1:18088'
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'env.ps1')

$projectRoot = Split-Path -Parent $PSScriptRoot
$venvPy = Join-Path $projectRoot '.venv\Scripts\python.exe'
$mvn = Join-Path $env:MAVEN_HOME 'bin\mvn.cmd'
$settings = Join-Path $projectRoot 'backend\maven-settings.xml'
$pom = Join-Path $projectRoot 'backend\pom.xml'
$surefireDir = Join-Path $projectRoot 'backend\target\surefire-reports'
$tmpDir = Join-Path $projectRoot 'reports\junit-tmp'
$pytestXml = Join-Path $tmpDir 'pytest_results.xml'
$summaryJson = Join-Path $projectRoot 'reports\latest_qa_summary.json'

New-Item -ItemType Directory -Force -Path $tmpDir | Out-Null
if (Test-Path -LiteralPath $pytestXml) { Remove-Item -Force -LiteralPath $pytestXml }

# 本轮只汇总新生成的 XML，编译失败时不保留旧的绿色摘要。
if (Test-Path -LiteralPath $summaryJson) { Remove-Item -LiteralPath $summaryJson }
if (Test-Path -LiteralPath $surefireDir) {
    Get-ChildItem -LiteralPath $surefireDir -File -Filter 'TEST-*.xml' | Remove-Item
}
Write-Host '=== [1/3] Running Maven JUnit 5 tests ==='
& $mvn -B -s $settings -f $pom test
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Host '=== [2/3] Checking live MySQL + Backend for pytest ==='
$pytestReason = '未检测到运行中的后端或 MySQL 连接未授权'
$canRunLive = $false
try {
    $null = Invoke-WebRequest -Uri "$BaseUrl/api/v1/health" -TimeoutSec 3 -NoProxy -ErrorAction Stop
    $canRunLive = $true
} catch {
    $pytestReason = "后端 $BaseUrl/api/v1/health 不可达或数据库未就绪"
}

$pytestArgs = @('-B', '-m', 'pytest', '-v', 'tests/pytest', "--junitxml=$pytestXml")
if ($canRunLive) {
    $env:DEVICEQA_BASE_URL = $BaseUrl
    $pytestReason = '已选择实库用例，实际执行情况见 pytest 明细'
} else {
    Write-Warning "SKIP live pytest: $pytestReason"
    $pytestArgs += @('-m', 'not live_db')
}
Push-Location $projectRoot
try {
    & $venvPy @pytestArgs
    $pytestExit = $LASTEXITCODE
} finally {
    Pop-Location
}

Write-Host '=== [3/3] Generating honest QA summary report ==='
& $venvPy -B (Join-Path $projectRoot 'scripts\summarize_qa_reports.py') --surefire-dir $surefireDir --pytest-xml $pytestXml --out $summaryJson --pytest-reason "$pytestReason"
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
exit $pytestExit
