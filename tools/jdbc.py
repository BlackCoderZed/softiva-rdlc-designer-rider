"""Fetch only the four pinned JDBC providers, without adding them to Rider's classpath."""
from pathlib import Path
from hashlib import sha256
from urllib.request import urlopen

root = Path(__file__).resolve().parent
dest = root.parent / "build" / "drivers"
dest.mkdir(parents=True, exist_ok=True)
for entry in (root / "drivers.sha256").read_text().splitlines():
    digest, url = entry.split()
    jar = dest / url.split("/")[-1]
    if jar.is_file() and sha256(jar.read_bytes()).hexdigest() == digest:
        continue
    with urlopen(url, timeout=45) as response:
        data = response.read()
    if sha256(data).hexdigest() != digest:
        raise ValueError("Invalid driver checksum for " + jar.name)
    jar.write_bytes(data)
