#requires -Version 7.0
# Compare two local backups without extracting books or printing account details.
param(
    [Parameter(Mandatory)][string]$First,
    [Parameter(Mandatory)][string]$Second,
    [Parameter(Mandatory)][string[]]$Books
)
$ErrorActionPreference = 'Stop'

function Read-ReaderSnapshot([string]$Path, [string[]]$Ids) {
    $archive = [System.IO.Compression.ZipFile]::OpenRead((Resolve-Path -LiteralPath $Path).Path)
    try {
        $index = $archive.GetEntry('free-reader-v1.json')
        if (!$index -or $index.Length -gt 64MB) { throw 'Missing or oversized reader manifest' }
        $reader = [System.IO.StreamReader]::new($index.Open())
        try { $data = ConvertFrom-Json -AsHashtable -InputObject $reader.ReadToEnd() }
        finally { $reader.Dispose() }
        foreach ($id in $Ids) {
            $entry = $archive.GetEntry("books/$id")
            $book = $data[$id]
            if (!$entry -or !$book.packed -or $book.id -ne $id) { throw "Missing book $id" }
            $stream = $entry.Open()
            try { $hash = (Get-FileHash -Algorithm SHA256 -InputStream $stream).Hash }
            finally { $stream.Dispose() }
            if ($hash -ne $id) { throw "Incorrect file contents for $id" }
            $marks = @($data.Values | Where-Object { $_.book -eq $id -and $_.id -like 'mark-*' } |
                Sort-Object -Property id |
                Select-Object id,type,at,member,page,offset,length,quote,comment,color,deleted)
            [pscustomobject]@{
                Id = $id
                Page = 1 + [int]$book.page
                Percent = $book.percent
                Offset = $book.offset
                Member = $book.member
                Bookmarks = @($marks | Where-Object { !$_.deleted -and $_.type -eq 'Закладка' } |
                    ForEach-Object { 1 + [int]$_.page } | Sort-Object) -join ','
                Records = ConvertTo-Json -Depth 8 -Compress -InputObject $marks
            }
        }
    } finally { $archive.Dispose() }
}

$ids = @($Books | ForEach-Object { (Get-FileHash -LiteralPath $_ -Algorithm SHA256).Hash.ToLowerInvariant() })
$a = @(Read-ReaderSnapshot $First $ids)
$b = @(Read-ReaderSnapshot $Second $ids)
for ($i = 0; $i -lt $ids.Count; $i++) {
    foreach ($field in 'Page','Percent','Offset','Member','Records') {
        if ($a[$i].$field -cne $b[$i].$field) { throw "Different $field for $($ids[$i])" }
    }
}
$a | Select-Object Id,Page,Percent,Offset,Bookmarks
