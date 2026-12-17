#!/usr/bin/env python3
"""Summarize SchemaSoakTest progress and optional JDK 17 G1 -Xlog:gc output."""
import argparse
import json
import math
from pathlib import Path
import re
from statistics import median


def summarize(log, gc_log):
    rows = []
    for line in log.read_text().splitlines():
        if ' state=' not in line or ' activeSeconds=' not in line:
            continue
        data = dict(re.findall(r'(\w+)=([\w.]+)', line))
        if 'evictions' in data:
            rows.append(data)
    if not rows:
        raise ValueError("No completed progress samples")
    last = rows[-1]
    output = {key: int(last[key]) for key in (
        'activeSeconds', 'switches', 'rejected', 'collected', 'pending',
        'gc', 'entries', 'plans', 'bytes', 'hits', 'grammarHits', 'evictions')}
    output['state'] = last['state']
    output['finished24h'] = last['state'] == 'finished' and output['activeSeconds'] >= 86400
    output['maxPendingAtSample'] = max(int(r['pending']) for r in rows)
    output['maxSampledMiB'] = max(float(r['maxMiB']) for r in rows)
    if gc_log:
        # Sort by JVM uptime, since log rotation order differs from filename order.
        pattern = re.compile(r'^\[([\d.]+)s\].*?Pause .*?->(\d+)M\(\d+M\) ([\d.]+)ms')
        samples = []
        for path in [gc_log] + list(gc_log.parent.glob(gc_log.name + '.[0-9]*')):
            for line in path.read_text().splitlines():
                match = pattern.search(line)
                if match:
                    samples.append(tuple(map(float, match.groups())))
        if not samples:
            raise ValueError("Expected G1 pause lines with JVM uptime and heap sizes in MiB")
        pauses = sorted(ms for _, _, ms in samples)
        output['pauseCount'] = len(pauses)
        output['pauseP95ms'] = pauses[math.ceil(0.95 * len(pauses)) - 1]
        output['pauseMaxMs'] = pauses[-1]
        by_hour = {}
        for seconds, heap, _ in sorted(samples):
            by_hour.setdefault(int(seconds // 3600), []).append(heap)
        output['postGcByUptimeHour'] = [
            dict(hour=hour, count=len(values), minMiB=min(values), medianMiB=median(values), maxMiB=max(values))
            for hour, values in by_hour.items()]
    return output


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('log', type=Path)
    parser.add_argument('--gc-log', type=Path)
    args = parser.parse_args()
    print(json.dumps(summarize(args.log, args.gc_log), indent=2))
