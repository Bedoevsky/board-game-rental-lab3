#Requires -Version 5.1
param(
    [string] $BaseUrl = 'http://127.0.0.1:18080',
    [string] $Date = ''
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http
$httpClient = [Net.Http.HttpClient]::new()
$httpClient.Timeout = [TimeSpan]::FromSeconds(5)
$clientToken = 'demo-client'
$staffToken = 'demo-staff'

function Check([bool] $Condition, [string] $Message) {
    if (-not $Condition) { throw $Message }
}

function Request(
    [string] $Path,
    [string] $Method = 'GET',
    [int] $ExpectedStatus = 200,
    [string] $Token = $clientToken,
    [string] $Key = '',
    [object] $Body = $null
) {
    $request = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::new($Method), "$BaseUrl$Path")
    $response = $null
    try {
        if ($Token) { $request.Headers.Authorization = [Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $Token) }
        if ($Key) { $request.Headers.Add('Idempotency-Key', $Key) }
        if ($null -ne $Body) {
            $json = ConvertTo-Json -InputObject $Body -Compress
            $request.Content = [Net.Http.StringContent]::new($json, [Text.Encoding]::UTF8, 'application/json')
        }
        $response = $httpClient.SendAsync($request).GetAwaiter().GetResult()
        $status = [int]$response.StatusCode
        $content = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
        Check ($status -eq $ExpectedStatus) "Expected HTTP $ExpectedStatus for $Method ${Path}, got $status ($content)"
        if ($ExpectedStatus -ge 400) {
            Check ($response.Content.Headers.ContentType.MediaType -eq 'application/problem+json') "Unexpected Content-Type for $Path"
        }
        [pscustomobject]@{
            Location = [string]$response.Headers.Location
            Body = if ($content) { ConvertFrom-Json -InputObject $content }
        }
    } finally {
        if ($response) { $response.Dispose() }
        $request.Dispose()
    }
}

function Until([scriptblock] $Probe, [string] $Message) {
    $deadline = (Get-Date).AddSeconds(15)
    do {
        $result = & $Probe
        if ($result) { return $result }
        Start-Sleep -Milliseconds 450
    } while ((Get-Date) -lt $deadline)
    throw $Message
}

function Available([string] $GameId, [string] $From, [string] $To) {
    (Request "/api/v1/availability?gameId=$GameId&pointId=$pointId&startsOn=$From&endsOn=$To").Body.available
}

$unauthenticated = (Request '/api/v1/games' -ExpectedStatus 401 -Token '').Body
Check ($unauthenticated.code -eq 'UNAUTHENTICATED') 'Expected UNAUTHENTICATED.'
$badPage = (Request '/api/v1/games?size=0' -ExpectedStatus 400).Body
Check ($badPage.code -eq 'VALIDATION_ERROR' -and $badPage.traceId -match '^[0-9a-f]{32}$') 'Expected a validation problem.'
$games = @((Request '/api/v1/games?size=2').Body.items)
Check ($games.Count -eq 2) 'The demo requires two games.'
$pointId = (Request '/api/v1/pickup-points').Body.items[0].pointId
$tomorrow = [datetime]::UtcNow.AddHours(3).Date.AddDays(1)
$candidates = if ($Date) { @([datetime]::ParseExact($Date, 'yyyy-MM-dd', [Globalization.CultureInfo]::InvariantCulture)) }
              else { 0..29 | ForEach-Object { $tomorrow.AddDays($_) } }
$slot = $null
foreach ($candidate in $candidates) {
    $starts = $candidate.ToString('yyyy-MM-dd')
    $ends = $candidate.AddDays(3).ToString('yyyy-MM-dd')
    $slotsPath = "/api/v1/pickup-slots?pointId=$pointId&date=$starts"
    $firstSlot = (Request $slotsPath).Body.items | Select-Object -First 1
    if ($firstSlot -and $firstSlot.remaining -eq 1 -and
        (Available $games[0].gameId $starts $ends) -and (Available $games[1].gameId $starts $ends)) {
        $slot = $firstSlot
        break
    }
}
Check ($null -ne $slot) 'No suitable demo slot or copies. Start with a new RunDir, or select another date.'

$rosterPath = "/api/v1/pickup-roster?pointId=$pointId&date=$starts"
$denied = (Request $rosterPath -ExpectedStatus 403).Body
Check ($denied.code -eq 'ACCESS_DENIED') 'Expected ACCESS_DENIED for a client accessing the roster.'

$body = @{
    gameId = $games[0].gameId
    pointId = $pointId
    slotId = $slot.slotId
    startsOn = $starts
    endsOn = $ends
}
$missingKey = (Request '/api/v1/bookings' -Method POST -Body $body -ExpectedStatus 400).Body
Check ($missingKey.code -eq 'VALIDATION_ERROR') 'Expected a validation problem for a missing key.'

$key = [guid]::NewGuid().ToString()
$accepted = Request '/api/v1/bookings' -Method POST -Key $key -Body $body -ExpectedStatus 202
$bookedId = $accepted.Body.bookingId
$statusUrl = $accepted.Body.statusUrl
Check ($accepted.Body.status -eq 'PENDING' -and $accepted.Location -eq $statusUrl) 'Expected 202 PENDING and Location.'
$booking = Until {
    $result = (Request $statusUrl).Body
    if ($result.status -eq 'CANCELLED') { throw "Happy path cancelled: $($result.failureCode)" }
    if ($result.status -eq 'CONFIRMED') { $result }
} 'The successful booking did not reach CONFIRMED.'
Check ($booking.quote.totalPriceKopecks -eq 3 * $games[0].dailyPriceKopecks) 'Unexpected quote for three days.'
Check (-not (Available $games[0].gameId $starts $ends)) 'The confirmed copy should be reserved.'
$repeat = (Request '/api/v1/bookings' -Method POST -Key $key -Body $body -ExpectedStatus 202).Body
Check ($repeat.bookingId -eq $bookedId) 'The same idempotency key and body must return the original booking ID.'
$changed = $body.Clone()
$changed.gameId = $games[1].gameId
$conflict = (Request '/api/v1/bookings' -Method POST -Key $key -Body $changed -ExpectedStatus 409).Body
Check ($conflict.code -eq 'IDEMPOTENCY_CONFLICT') 'Expected IDEMPOTENCY_CONFLICT for the same key with changed body.'
$foreign = (Request $statusUrl -Token 'demo-other-client' -ExpectedStatus 404).Body
Check ($foreign.code -eq 'BOOKING_NOT_FOUND') 'A different client should not see the booking.'

$roster = Until {
    (Request $rosterPath -Token $staffToken).Body.items | Where-Object bookingId -eq $bookedId
} 'The confirmation did not reach the pickup service.'
Check ($roster.slotId -eq $slot.slotId) 'The roster entry has the wrong slot.'
$confirmedNotice = Until {
    (Request '/api/v1/notifications?size=100').Body.items | Where-Object {
        $_.bookingId -eq $bookedId -and $_.type -eq 'BOOKING_CONFIRMED' -and $_.telegramStatus -eq 'SENT'
    }
} 'The confirmation did not reach notifications and the Telegram mock.'
Check ([bool]$confirmedNotice.notificationId) 'Expected a notification ID.'
Write-Host "PASS 202 -> CONFIRMED, price, idempotency, reserved copy, pickup roster and confirmation notification: $bookedId"

Check (Available $changed.gameId $starts $ends) 'The second copy must be available before trying the full slot.'
$second = (Request '/api/v1/bookings' -Method POST -Key ([guid]::NewGuid().ToString()) -Body $changed -ExpectedStatus 202).Body
$cancelled = Until {
    $result = (Request $second.statusUrl).Body
    if ($result.status -eq 'CONFIRMED') { throw 'The full slot unexpectedly accepted the booking.' }
    if ($result.status -eq 'CANCELLED') { $result }
} 'The failed booking did not reach CANCELLED.'
Check ($cancelled.failureCode -eq 'SLOT_FULL') 'Expected SLOT_FULL.'
Check (Available $changed.gameId $starts $ends) 'The second copy must be released by compensation.'
Check (-not (Available $games[0].gameId $starts $ends)) 'Compensation must keep the original confirmed reservation.'
$rosterAfter = (Request $rosterPath -Token $staffToken).Body.items
Check (-not ($rosterAfter | Where-Object bookingId -eq $second.bookingId)) 'A cancelled booking must not appear on the roster.'
$cancelNotice = Until {
    (Request '/api/v1/notifications?size=100').Body.items | Where-Object {
        $_.bookingId -eq $second.bookingId -and $_.type -eq 'BOOKING_CANCELLED'
    }
} 'The cancellation event did not reach notifications.'
Check ($cancelNotice.message -like '*SLOT_FULL*') 'The notification should include the failure reason.'
Write-Host "PASS 202 -> CANCELLED with SLOT_FULL, released copy, no roster entry and cancellation notification: $($second.bookingId)"
Write-Host 'PASS Problem Details, authentication, role checks and ownership isolation.'
$httpClient.Dispose()
