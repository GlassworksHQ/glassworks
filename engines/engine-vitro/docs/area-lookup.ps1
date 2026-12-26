# Run from the repository root with PowerShell 7 and JDK 17 after Gradle has cached Kotlin.
# ./engines/engine-vitro/docs/area-lookup.ps1 08179565bc
# Compare the same isolated HaDisplay methods, without Android, JSON parsing or card rendering.
param([string]$Base = '08179565bc')
$ErrorActionPreference = 'Stop'
$path = 'engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/data/HaDisplay.kt'
$dir = New-Item -ItemType Directory -Path (Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid()))
$java = Join-Path $env:JAVA_HOME 'bin/java'
$cp = (Get-ChildItem "$HOME/.gradle/caches/modules-2/files-2.1" -Recurse -Filter '*.jar' |
    Where-Object Name -Match 'kotlin-compiler-embeddable-2.2.10|kotlin-stdlib-2.2.10|kotlinx-coroutines-core-jvm-1.8.0|annotations-13|kotlin-reflect-1.6' |
    Select-Object -ExpandProperty FullName) -join [IO.Path]::PathSeparator

function Get-SourceBlock($start, $end) {
    $i = $src.IndexOf($start)
    $src.Substring($i, $src.IndexOf($end, $i) - $i)
}

foreach ($version in @($Base, 'working-tree')) {
    $src = if ($version -eq 'working-tree') { Get-Content $path -Raw } else { (git show "${Base}:$path") -join "`n" }
    $source = "import java.util.Collections`n" +
        (Get-SourceBlock 'object HaDisplay {' '/** Devices whose name') +
        (Get-SourceBlock '@Volatile var registry:' 'private val componentIcons') +
        (Get-SourceBlock 'fun areaOf(entityId:' '/** HA keeps context names')
    $source + @'
    fun fixture(n: Int) {
        registry = (0 until n).associate {
            "sensor.s$it" to Entry("test", null, null, null, deviceId="d${it/4}", hidden=it%11==0, categorized=it%7==0)
        }
        deviceRegistry = Devices(emptyMap(), (0 until n/4).associate { "d$it" to "area${it%40}" },
            emptyMap(), emptySet(), emptySet(), emptyMap())
    }
    fun refresh() { registry = registry }
}
fun usedHeap(): Long {
    repeat(3) { System.gc() }
    val runtime = Runtime.getRuntime()
    return runtime.totalMemory() - runtime.freeMemory()
}
fun main(args: Array<String>) {
    val bean = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    val tid = Thread.currentThread().id
    val ids = List(20) { "area$it" }
    for (n in listOf(1000, 10000, 50000, 100000)) {
        HaDisplay.fixture(n)
        if ("heap" in args) {
            HaDisplay.areaEntityIds(ids.first())
            val deltas = List(7) {
                HaDisplay.refresh()
                val before = usedHeap()
                HaDisplay.areaEntityIds(ids.first())
                usedHeap() - before
            }
            println("$n approximate retained bytes=${deltas.sorted()[3]}")
            continue
        }
        for (mode in listOf("cold1", "cold20", "warm20")) {
            val times = LongArray(101)
            val bytes = LongArray(101)
            var total = 0
            val count = if (mode == "cold1") 1 else 20
            for (r in -49..100) {
                if (mode != "warm20") HaDisplay.refresh()
                val b = bean.getThreadAllocatedBytes(tid)
                val t = System.nanoTime()
                for (i in 0 until count) total += HaDisplay.areaEntityIds(ids[i]).size
                val elapsed = System.nanoTime() - t
                if (r >= 0) {
                    times[r] = elapsed
                    bytes[r] = bean.getThreadAllocatedBytes(tid) - b
                }
            }
            times.sort()
            bytes.sort()
            println("$n $mode p50_ns=${times[50]} p95_ns=${times[95]} allocated_B=${bytes[50]} total=$total")
        }
    }
}
'@ | Set-Content "$dir/Area.kt"
    & $java -cp $cp org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -cp $cp "$dir/Area.kt" -d "$dir/area.jar"
    if ($LASTEXITCODE) { throw 'Compilation failed' }
    foreach ($heap in @('128m', '48m')) {
        Write-Output "$version $heap"
        & $java "-Xmx$heap" -XX:ActiveProcessorCount=2 -cp "$dir/area.jar$([IO.Path]::PathSeparator)$cp" AreaKt
        if ($LASTEXITCODE) { throw 'Benchmark failed' }
    }
    & $java -Xms128m -Xmx128m -XX:-UseTLAB -XX:+UseSerialGC -cp "$dir/area.jar$([IO.Path]::PathSeparator)$cp" AreaKt heap
    if ($LASTEXITCODE) { throw 'Heap measurement failed' }
}
