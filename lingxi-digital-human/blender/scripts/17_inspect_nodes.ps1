param([string]$Path = "e:\ICT\Medical\ylysh-web\public\digital-human\elder-female.glb")
$fs = [System.IO.File]::OpenRead($Path)
try {
    $fs.Read((New-Object byte[] 12), 0, 12) | Out-Null
    $lb = New-Object byte[] 4; $fs.Read($lb, 0, 4) | Out-Null
    $n = [BitConverter]::ToInt32($lb, 0)
    $fs.Read((New-Object byte[] 4), 0, 4) | Out-Null
    $jb = New-Object byte[] $n; $fs.Read($jb, 0, $n) | Out-Null
} finally { $fs.Close() }
$j = [Text.Encoding]::UTF8.GetString($jb) | ConvertFrom-Json

"nodes=$($j.nodes.Count)"
for ($i = 0; $i -lt $j.nodes.Count; $i++) {
    "node[$i] name=$($j.nodes[$i].name) mesh=$($j.nodes[$i].mesh)"
}
foreach ($m in $j.meshes) { "mesh $($m.name) prims=$($m.primitives.Count)" }
foreach ($a in $j.animations) {
    foreach ($ch in $a.channels) {
        $t = $ch.target
        "clip=$($a.name) node=$($t.node) path=$($t.path)"
    }
}
