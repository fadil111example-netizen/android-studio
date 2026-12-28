#!/bin/bash
# Ringkas Ubuntu: buang cache yang aman dihapus (tidak menghapus REA/Ghidra/Python/Node).
D="$HOME/.acs/distro/ubuntu"
echo "##PROGRESS 10|Ukuran Ubuntu sebelum: $(du -sh "$D" 2>/dev/null | cut -f1)"
acs-distro run -- bash -c 'apt-get clean; rm -rf /var/lib/apt/lists/* /var/cache/apt/archives/*.deb /root/.gradle/caches /root/.gradle/daemon /root/.gradle/native /root/.cache /root/.npm/_cacache /tmp/*; rm -f /opt/tools/*.zip' || true
echo "##PROGRESS 100|Ukuran Ubuntu sesudah: $(du -sh "$D" 2>/dev/null | cut -f1)"
