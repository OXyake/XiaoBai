"""Private, hash-checked source inputs shared by the three APK builders."""
from pathlib import Path
import hashlib


class InputSnapshot:
    """Copy each input once; compile and describe those exact private bytes."""
    def __init__(self, root, destination, files):
        self.root = Path(root).absolute()
        self.destination = Path(destination).absolute()
        self.source_sha256 = {}
        self.destination.mkdir(mode=0o700)
        for source in sorted(set(Path(file).absolute() for file in files)):
            relative = source.relative_to(self.root)
            if source.is_symlink() or not source.is_file():
                raise ValueError('Build source must be a regular file: '+str(source))
            raw = source.read_bytes()
            target = self.destination/relative
            target.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
            target.write_bytes(raw)
            target.chmod(0o400)
            self.source_sha256[str(relative)] = hashlib.sha256(raw).hexdigest()
        self.verify()

    def path(self, source):
        relative = str(Path(source).absolute().relative_to(self.root))
        if relative not in self.source_sha256:
            raise ValueError('Build input was not captured: '+relative)
        return self.destination/relative

    def verify(self):
        for relative, expected in self.source_sha256.items():
            target = self.destination/relative
            if target.is_symlink() or not target.is_file() or hashlib.sha256(target.read_bytes()).hexdigest() != expected:
                raise ValueError('Build input snapshot changed: '+relative)
