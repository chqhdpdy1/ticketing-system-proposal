param([switch]$SiteOnly)

$ErrorActionPreference = 'Stop'
$projectDirectory = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$launcherDirectory = Join-Path ([Environment]::GetFolderPath('LocalApplicationData')) 'TicketingTool'
$cinemaAddressFile = Join-Path $launcherDirectory 'cinema-url.txt'

if ($SiteOnly) {
    try {
        $url = 'http://127.0.0.1:8080'
        if (Test-Path -LiteralPath $cinemaAddressFile) {
            $url = [IO.File]::ReadAllText($cinemaAddressFile).Trim()
        }
        if ($url -notmatch '^http://127\.0\.0\.1:\d{1,5}$') { throw '잘못된 시연 주소입니다.' }
        $ready = Invoke-RestMethod -Uri "$url/api/ready" -TimeoutSec 4
        if (!$ready.ready -or $ready.slug -ne 'cinema') { throw '영화관이 준비되지 않았습니다.' }
        Start-Process "$url/"
        exit 0
    } catch {
        Write-Host '먼저 Start-Admin.cmd를 실행하고 기본 영화관이 준비될 때까지 기다려 주세요.' -ForegroundColor Yellow
        exit 1
    }
}

Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
[Windows.Forms.Application]::EnableVisualStyles()
$utf8 = New-Object Text.UTF8Encoding($false)

function New-WslProcess([string]$Arguments, [bool]$Redirect) {
    $settings = New-Object Diagnostics.ProcessStartInfo
    $settings.FileName = 'wsl.exe'
    $settings.Arguments = "-d Ubuntu -u root -- $Arguments"
    $settings.WorkingDirectory = $projectDirectory
    $settings.UseShellExecute = $false
    $settings.CreateNoWindow = $true
    if ($Redirect) {
        $settings.RedirectStandardInput = $true
        $settings.RedirectStandardOutput = $true
        $settings.RedirectStandardError = $true
        $settings.StandardOutputEncoding = $utf8
        $settings.StandardErrorEncoding = $utf8
    }
    return [Diagnostics.Process]::Start($settings)
}

function Invoke-SiteManager([hashtable]$Request) {
    $process = New-WslProcess 'python3 scripts/site_manager.py ui' $true
    try {
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        $data = $utf8.GetBytes(($Request | ConvertTo-Json -Compress))
        $process.StandardInput.BaseStream.Write($data, 0, $data.Length)
        $process.StandardInput.Close()
        while (!$process.WaitForExit(100)) { [Windows.Forms.Application]::DoEvents() }
        $output = $stdout.GetAwaiter().GetResult()
        $err = $stderr.GetAwaiter().GetResult()
        if ($process.ExitCode -ne 0) { throw ($err.Trim()) }
        return (ConvertFrom-Json -InputObject $output)
    } finally {
        $process.Dispose()
    }
}

function Add-Button($parentControl, [string]$caption, [scriptblock]$onClick) {
    $button = New-Object Windows.Forms.Button
    $button.Text = $caption
    $button.AutoSize = $true
    $button.Height = 34
    $button.Margin = New-Object Windows.Forms.Padding(0, 3, 8, 3)
    $button.Add_Click($onClick)
    $parentControl.Controls.Add($button)
    return $button
}

function Get-NewSite {
    $dialog = New-Object Windows.Forms.Form
    $dialog.Text = '새 독립 사이트'
    $dialog.Font = $form.Font
    $dialog.StartPosition = 'CenterParent'
    $dialog.FormBorderStyle = 'FixedDialog'
    $dialog.MaximizeBox = $false
    $dialog.MinimizeBox = $false
    $dialog.ClientSize = New-Object Drawing.Size(520, 405)
    $fields = @{}
    $fieldNames = @('name', 'slug', 'template', 'password', 'port', 'context', 'url', 'bind')
    $labels = @('사이트 이름', '식별자', '판매 템플릿', 'admin 초기 비밀번호', '호스트 포트 (자동 선택 가능)', 'Docker context', '공개 주소 (원격 서버용)', '호스트 바인딩 IPv4')
    for ($i = 0; $i -lt $fieldNames.Length; $i++) {
        $top = 18 + $i * 40
        $label = New-Object Windows.Forms.Label
        $label.Text = $labels[$i]
        $label.AutoSize = $true
        $label.Location = New-Object Drawing.Point(15, ($top + 4))
        $dialog.Controls.Add($label)
        $field = $fieldNames[$i]
        if ($field -eq 'template') {
            $inputBox = New-Object Windows.Forms.ComboBox
            $inputBox.DropDownStyle = 'DropDownList'
            [void]$inputBox.Items.AddRange(@('좌석형', '수량형'))
            $inputBox.SelectedIndex = 0
        } else {
            $inputBox = New-Object Windows.Forms.TextBox
            if ($field -eq 'password') { $inputBox.UseSystemPasswordChar = $true }
            if ($field -eq 'context') { $inputBox.Text = 'default' }
            if ($field -eq 'bind') { $inputBox.Text = '127.0.0.1' }
        }
        $inputBox.Location = New-Object Drawing.Point(215, $top)
        $inputBox.Width = 285
        $fields[$field] = $inputBox
        $dialog.Controls.Add($inputBox)
    }
    $submit = New-Object Windows.Forms.Button
    $submit.Text = '생성 및 시작'
    $submit.SetBounds(272, 347, 125, 37)
    $submit.DialogResult = 'OK'
    $cancel = New-Object Windows.Forms.Button
    $cancel.Text = '취소'
    $cancel.SetBounds(408, 347, 90, 37)
    $cancel.DialogResult = 'Cancel'
    $dialog.Controls.AddRange(@($submit, $cancel))
    $dialog.AcceptButton = $submit
    $dialog.CancelButton = $cancel
    try {
        if ($dialog.ShowDialog($form) -ne 'OK') { return }
        $newSite = @{ action = 'create' }
        foreach ($name in $fieldNames) { $newSite[$name] = $fields[$name].Text }
        $newSite.template = @('cinema','goods')[$fields.template.SelectedIndex]
        return $newSite
    } finally {
        $fields.password.Clear()
        $dialog.Dispose()
    }
}

function Read-SiteList {
    $sites = @(Invoke-SiteManager @{ action = 'list' })
    $old = if ($siteList.SelectedItems.Count) { $siteList.SelectedItems[0].Tag.slug }
    $siteList.BeginUpdate()
    try {
        $siteList.Items.Clear()
        foreach ($site in $sites) {
            $row = New-Object Windows.Forms.ListViewItem($site.name)
            $row.Tag = $site
            [void]$row.SubItems.Add($site.slug)
            [void]$row.SubItems.Add($site.context)
            [void]$row.SubItems.Add($site.url)
            [void]$siteList.Items.Add($row)
            if ($site.slug -eq $old) { $row.Selected = $true }
            if ($site.slug -eq 'cinema') {
                [void][IO.Directory]::CreateDirectory($launcherDirectory)
                [IO.File]::WriteAllText($cinemaAddressFile, $site.url, $utf8)
            }
        }
        if (!$siteList.SelectedItems.Count -and $siteList.Items.Count) { $siteList.Items[0].Selected = $true }
    } finally {
        $siteList.EndUpdate()
    }
}

function Invoke-DashboardAction([hashtable]$Request, [string]$Message) {
    if ($script:busy) { return }
    $script:busy = $true
    $toolbar.Enabled = $false
    $statusLabel.Text = $Message
    $form.Refresh()
    try {
        $result = Invoke-SiteManager $Request
        if ($result.context -eq 'default' -and $Request.action -in @('demo', 'create', 'start')) {
            # The independent WSL client releases itself after the last local site stops.
            $keeper = New-WslProcess 'python3 scripts/site_manager.py wsl-keepalive' $false
            $keeper.Dispose()
        }
        $statusLabel.Text = switch ($Request.action) {
            'status' { "$($result.name) · $($result.status)" }
            'stop' { "$($result.name) 중지 완료" }
            default { "$($result.name) 준비 완료 · $($result.url)" }
        }
    } catch {
        $statusLabel.Text = '작업을 완료하지 못했습니다. 등록된 사이트는 다시 시작할 수 있습니다.'
        [void][Windows.Forms.MessageBox]::Show($form, $_.Exception.Message, '사이트 관리', 'OK', 'Warning')
    } finally {
        try { Read-SiteList } catch { $statusLabel.Text = $_.Exception.Message }
        $toolbar.Enabled = $true
        $script:busy = $false
    }
}

function Invoke-Selected([string]$Action) {
    if ($script:busy -or !$siteList.SelectedItems.Count) { return }
    $site = $siteList.SelectedItems[0].Tag
    switch ($Action) {
        'public' { Start-Process ($site.url + '/'); return }
        'admin' { Start-Process ($site.url + '/admin'); return }
        'stop' {
            $answer = [Windows.Forms.MessageBox]::Show($form, "$($site.name) 사이트를 중지할까요?", '사이트 중지', 'YesNo', 'Question')
            if ($answer -ne 'Yes') { return }
        }
    }
    Invoke-DashboardAction @{ action = $Action; slug = $site.slug } "$($site.name) 작업 중…"
}

$form = New-Object Windows.Forms.Form
$form.Text = '선착순 사이트 관리 도구'
$form.Font = New-Object Drawing.Font('Malgun Gothic', 10)
$form.StartPosition = 'CenterScreen'
$form.ClientSize = New-Object Drawing.Size(870, 415)
$form.MinimumSize = New-Object Drawing.Size(790, 370)
$layout = New-Object Windows.Forms.TableLayoutPanel
$layout.Dock = 'Fill'
$layout.Padding = New-Object Windows.Forms.Padding(16)
$layout.ColumnCount = 1
$layout.RowCount = 4
foreach ($height in @(44, 0, 54, 42)) {
    $style = New-Object Windows.Forms.RowStyle
    if ($height) { $style.SizeType = 'Absolute'; $style.Height = $height }
    else { $style.SizeType = 'Percent'; $style.Height = 100 }
    [void]$layout.RowStyles.Add($style)
}
$heading = New-Object Windows.Forms.Label
$heading.Text = '독립 사이트 관리'
$heading.Font = New-Object Drawing.Font('Malgun Gothic', 16, [Drawing.FontStyle]::Bold)
$heading.Dock = 'Fill'
$siteList = New-Object Windows.Forms.ListView
$siteList.Dock = 'Fill'
$siteList.View = 'Details'
$siteList.FullRowSelect = $true
$siteList.MultiSelect = $false
$siteList.HideSelection = $false
[void]$siteList.Columns.Add('사이트', 175)
[void]$siteList.Columns.Add('식별자', 115)
[void]$siteList.Columns.Add('Docker context', 130)
[void]$siteList.Columns.Add('공개 주소', 320)
$toolbar = New-Object Windows.Forms.FlowLayoutPanel
$toolbar.Dock = 'Fill'
$toolbar.Padding = New-Object Windows.Forms.Padding(0, 7, 0, 0)
[void](Add-Button $toolbar '새 사이트' {
    $request = Get-NewSite
    if ($request) { Invoke-DashboardAction $request '새 사이트와 전용 서버를 준비하는 중…' }
})
[void](Add-Button $toolbar '시작' { Invoke-Selected 'start' })
[void](Add-Button $toolbar '중지' { Invoke-Selected 'stop' })
[void](Add-Button $toolbar '상태 확인' { Invoke-Selected 'status' })
[void](Add-Button $toolbar '사이트 열기' { Invoke-Selected 'public' })
[void](Add-Button $toolbar '운영자 페이지' { Invoke-Selected 'admin' })
$statusLabel = New-Object Windows.Forms.Label
$statusLabel.Dock = 'Fill'
$statusLabel.Text = '관리 도구 준비 중…'
$layout.Controls.Add($heading, 0, 0)
$layout.Controls.Add($siteList, 0, 1)
$layout.Controls.Add($toolbar, 0, 2)
$layout.Controls.Add($statusLabel, 0, 3)
$form.Controls.Add($layout)
$script:busy = $false
$form.Add_FormClosing({ param($sender, $eventArgs)
    if ($script:busy) { $eventArgs.Cancel = $true }
})
$form.Add_Shown({ Invoke-DashboardAction @{ action = 'demo' } '기본 영화관 서버를 준비하는 중…' })
try {
    [void]$form.ShowDialog()
} finally {
    $form.Dispose()
}
