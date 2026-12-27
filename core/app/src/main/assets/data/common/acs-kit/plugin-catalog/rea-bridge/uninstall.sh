#!/bin/bash
echo "##PROGRESS 20|Menghapus REA (npm)"; npm rm -g rea-agents 2>&1 || true
echo "##PROGRESS 70|Menghapus Nexus Bridge"; rm -rf "$HOME/.acs/rea-bridge"
echo "##PROGRESS 100|Selesai"
