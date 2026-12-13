param(
  [string]$GatewayUrl = "http://localhost:8080",
  [string]$KeycloakUrl = "http://localhost:8180",
  [string]$PrometheusUrl = "http://localhost:9090",
  [string]$ClientId = "payment-client",
  [string]$ClientSecret = "payment-client-local-secret",
  [int]$Concurrency = 25,
  [ValidateSet("All", "IdempotencyStorm", "HotAccount", "TrafficSpike")]
  [string]$Scenario = "All"
)

$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.Net.Http

$AliceId = "11111111-1111-1111-1111-111111111111"
$BobId   = "22222222-2222-2222-2222-222222222222"

Write-Host "==================================================================" -ForegroundColor Cyan
Write-Host " Payment System High-Concurrency Simulator" -ForegroundColor Cyan
Write-Host " Gateway: $GatewayUrl | Keycloak: $KeycloakUrl | Threads: $Concurrency" -ForegroundColor Cyan
Write-Host "==================================================================" -ForegroundColor Cyan

# Ensure Grafana (:3000) and Prometheus (:9090) port-forwards are active if running on Kind in WSL
try {
  $null = Invoke-WebRequest -Uri "http://localhost:3000/api/health" -UseBasicParsing -TimeoutSec 2
} catch {
  Write-Host "[INFO] Starting localhost port-forward for Grafana (:3000) and Prometheus (:9090)..." -ForegroundColor Yellow
  wsl -d Ubuntu-24.04 -- bash -lc "nohup kubectl port-forward -n payment svc/grafana 3000:3000 >/tmp/grafana-pf.log 2>&1 </dev/null & nohup kubectl port-forward -n payment svc/prometheus 9090:9090 >/tmp/prometheus-pf.log 2>&1 </dev/null & sleep 1" | Out-Null
}

# 1. Acquire OAuth2 Access Token from Keycloak
$tokenEndpoint = "$KeycloakUrl/realms/payment/protocol/openid-connect/token"
$tokenResponse = Invoke-RestMethod -Method Post -Uri $tokenEndpoint -ContentType "application/x-www-form-urlencoded" -Body @{
  grant_type    = "client_credentials"
  client_id     = $ClientId
  client_secret = $ClientSecret
}
$accessToken = $tokenResponse.access_token
if (-not $accessToken) {
  throw "Failed to obtain access_token from $tokenEndpoint"
}
Write-Host "[OK] Acquired JWT from Keycloak for client '$ClientId'" -ForegroundColor Green

function Get-AccountBalance([string]$AccountId) {
  $headers = @{ Authorization = "Bearer $accessToken" }
  return Invoke-RestMethod -Method Get -Uri "$GatewayUrl/api/accounts/$AccountId" -Headers $headers
}

$aliceBefore = Get-AccountBalance $AliceId
$bobBefore   = Get-AccountBalance $BobId
$totalBefore = [int64]$aliceBefore.availableMinor + [int64]$bobBefore.availableMinor

Write-Host ("Initial Balances -> Alice: {0} ({1} minor) | Bob: {2} ({3} minor) | Total: {4} minor" -f `
  $aliceBefore.available, $aliceBefore.availableMinor, $bobBefore.available, $bobBefore.availableMinor, $totalBefore)

$httpClient = [System.Net.Http.HttpClient]::new()
$httpClient.Timeout = [TimeSpan]::FromSeconds(15)
$httpClient.DefaultRequestHeaders.Authorization = [System.Net.Http.Headers.AuthenticationHeaderValue]::new("Bearer", $accessToken)

function Invoke-ConcurrentPayments {
  param(
    [string]$Title,
    [string[]]$IdempotencyKeys,
    [string]$FromAccount,
    [string]$ToAccount,
    [string]$Amount
  )

  Write-Host "`n--- $Title ($($IdempotencyKeys.Count) concurrent requests) ---" -ForegroundColor Yellow
  $bodyJson = (@{
    fromAccountId = $FromAccount
    toAccountId   = $ToAccount
    amount        = $Amount
    currency      = "USD"
  } | ConvertTo-Json -Compress)

  $stopwatch = [System.Diagnostics.Stopwatch]::StartNew()
  $tasks = [System.Collections.Generic.List[System.Threading.Tasks.Task[System.Net.Http.HttpResponseMessage]]]::new()

  foreach ($key in $IdempotencyKeys) {
    $req = [System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::Post, "$GatewayUrl/api/payments")
    $req.Headers.Add("Idempotency-Key", $key)
    $req.Content = [System.Net.Http.StringContent]::new($bodyJson, [System.Text.Encoding]::UTF8, "application/json")
    $tasks.Add($httpClient.SendAsync($req))
  }

  [System.Threading.Tasks.Task]::WaitAll($tasks.ToArray())
  $stopwatch.Stop()

  $summary = @{}
  $instances = @{}

  foreach ($task in $tasks) {
    $resp = $task.Result
    $status = [int]$resp.StatusCode
    $replayed = "false"
    if ($resp.Headers.Contains("Idempotency-Replayed")) {
      $replayed = ($resp.Headers.GetValues("Idempotency-Replayed") | Select-Object -First 1)
    }
    $instance = "gateway-or-unknown"
    if ($resp.Headers.Contains("X-Payment-Instance")) {
      $instance = ($resp.Headers.GetValues("X-Payment-Instance") | Select-Object -First 1)
    }
    $content = $resp.Content.ReadAsStringAsync().GetAwaiter().GetResult()
    $errorCode = ""
    if ($status -ge 400 -and $content) {
      try {
        $parsed = $content | ConvertFrom-Json
        if ($parsed.error) { $errorCode = $parsed.error }
        elseif ($parsed.rejectionReason) { $errorCode = $parsed.rejectionReason }
      } catch {}
    }

    $bucket = if ($status -eq 201) {
      "201 POSTED (replayed=$replayed)"
    } elseif ($errorCode) {
      "$status $errorCode"
    } else {
      "HTTP $status"
    }

    $summary[$bucket] = ($summary[$bucket] -as [int]) + 1
    $instances[$instance] = ($instances[$instance] -as [int]) + 1
    $resp.Dispose()
  }

  Write-Host ("Completed in {0} ms ({1:N1} req/sec)" -f $stopwatch.ElapsedMilliseconds, ($IdempotencyKeys.Count * 1000.0 / [Math]::Max(1, $stopwatch.ElapsedMilliseconds)))
  Write-Host "Outcome Breakdown:"
  foreach ($k in ($summary.Keys | Sort-Object)) {
    Write-Host ("  {0,-36} : {1}" -f $k, $summary[$k])
  }
  Write-Host "Replica Distribution (X-Payment-Instance):"
  foreach ($inst in ($instances.Keys | Sort-Object)) {
    Write-Host ("  {0,-36} : {1}" -f $inst, $instances[$inst])
  }
}

try {
  $runId = [Guid]::NewGuid().ToString("N").Substring(0, 8)

  if ($Scenario -in @("All", "IdempotencyStorm")) {
    $sharedKey = "sim-storm-$runId-shared"
    $stormKeys = 1..$Concurrency | ForEach-Object { $sharedKey }
    Invoke-ConcurrentPayments -Title "Scenario 1: Duplicate Idempotency-Key Storm" `
      -IdempotencyKeys $stormKeys -FromAccount $AliceId -ToAccount $BobId -Amount "1.00"
  }

  if ($Scenario -in @("All", "HotAccount")) {
    $hotKeys = 1..$Concurrency | ForEach-Object { "sim-hot-$runId-{0:D4}" -f $_ }
    Invoke-ConcurrentPayments -Title "Scenario 2: Hot-Account Concurrent Debit Burst" `
      -IdempotencyKeys $hotKeys -FromAccount $AliceId -ToAccount $BobId -Amount "0.50"
  }

  if ($Scenario -in @("All", "TrafficSpike")) {
    $spikeCount = $Concurrency * 2
    $spikeKeys = 1..$spikeCount | ForEach-Object { "sim-spike-$runId-{0:D4}" -f $_ }
    Invoke-ConcurrentPayments -Title "Scenario 3: High-Concurrency Traffic Spike (Bulkhead & RateLimiter)" `
      -IdempotencyKeys $spikeKeys -FromAccount $AliceId -ToAccount $BobId -Amount "0.10"
  }
}
finally {
  $httpClient.Dispose()
}

$aliceAfter = Get-AccountBalance $AliceId
$bobAfter   = Get-AccountBalance $BobId
$totalAfter = [int64]$aliceAfter.availableMinor + [int64]$bobAfter.availableMinor

Write-Host "`n==================================================================" -ForegroundColor Cyan
Write-Host ("Final Balances   -> Alice: {0} ({1} minor) | Bob: {2} ({3} minor) | Total: {4} minor" -f `
  $aliceAfter.available, $aliceAfter.availableMinor, $bobAfter.available, $bobAfter.availableMinor, $totalAfter)
if ($totalBefore -eq $totalAfter) {
  Write-Host "[INVARIANT PASSED] Total money conserved across all concurrent waves ($totalAfter minor units)." -ForegroundColor Green
} else {
  Write-Host "[INVARIANT FAILED] Total money changed from $totalBefore to $totalAfter!" -ForegroundColor Red
}
Write-Host "Grafana Dashboard : http://localhost:3000/d/payment-distributed-overview" -ForegroundColor Cyan
Write-Host "Prometheus UI     : $PrometheusUrl" -ForegroundColor Cyan
Write-Host "==================================================================" -ForegroundColor Cyan
