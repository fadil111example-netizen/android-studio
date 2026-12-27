#!/bin/bash
acs-runtime apt radare2 || acs-distro run -- sh -c 'apt-get install -y radare2 || (git clone --depth 1 https://github.com/radareorg/radare2 /opt/radare2 && /opt/radare2/sys/install.sh)'
