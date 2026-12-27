# Android Code Studio terminal kit — dimuat oleh /etc/profile.d (login shell).
export ACS_HOME="$HOME/.acs"
if [ -d "$ACS_HOME/shims" ] && [ "$(cat "$ACS_HOME/mode" 2>/dev/null)" != "native" ]; then
  case ":$PATH:" in *":$ACS_HOME/shims:"*) ;; *) export PATH="$ACS_HOME/shims:$PATH" ;; esac
fi
case ":$PATH:" in *":$HOME/.local/bin:"*) ;; *) export PATH="$HOME/.local/bin:$PATH" ;; esac
export NPM_CONFIG_UPDATE_NOTIFIER=false

if [ -n "${BASH_VERSION:-}" ]; then

  # 'pkg' dengan pengaman versi: bila repo apt aplikasi lebih lama dari rilis resmi (atau paket
  # tidak ada, mis. golang/rust), tawarkan runtime TERBARU lewat acs-runtime.
  pkg() {
    local real="$PREFIX/bin/pkg" sub="${1:-}" rc=0 a rt
    case "$sub" in
      install|i|add|reinstall) ;;
      upgrade|full-upgrade|up)
        "$real" "$@"; rc=$?
        [ -x "$PREFIX/bin/acs-runtime" ] && [ -d "$ACS_HOME/shims" ] && "$PREFIX/bin/acs-runtime" check --quiet
        return $rc ;;
      *) "$real" "$@"; return $? ;;
    esac
    "$real" "$@"; rc=$?
    for a in "${@:2}"; do
      case "$a" in -*) continue ;; esac
      rt=""
      case "$a" in
        nodejs|nodejs-lts|node|npm) rt=node ;;
        python|python3|python-pip)  rt=python ;;
        golang|go)                  rt=go ;;
        rust|rustc|cargo)           rt=rust ;;
      esac
      if [ -n "$rt" ]; then
        local need=0
        [ $rc -ne 0 ] && need=1
        if [ $need -eq 0 ]; then "$PREFIX/bin/acs-runtime" hint "$a"; [ $? -eq 2 ] && need=1; fi
        if [ $need -eq 1 ]; then
          local ans="y"
          if [ "${ACS_AUTO_LATEST:-ask}" = "ask" ] && [ -t 0 ]; then
            read -t 20 -r -p "Pasang $rt versi TERBARU (resmi) sekarang? [Y/n] " ans || ans="y"
          elif [ "${ACS_AUTO_LATEST:-ask}" = "0" ]; then ans="n"; fi
          case "${ans:-y}" in n|N) echo "Lewati. Kapan saja: acs-runtime install $rt" ;; *) "$PREFIX/bin/acs-runtime" install "$rt" && rc=0 ;; esac
        fi
      elif [ $rc -ne 0 ]; then
        echo "Paket '$a' tidak ada di repo aplikasi. Coba dari Ubuntu terbaru: acs-runtime apt $a"
      fi
    done
    return $rc
  }

  command_not_found_handle() {
    case "$1" in
      node|npm|npx|corepack) echo "$1: belum terpasang. Versi terbaru: acs-runtime install node" >&2 ;;
      python|python3|pip|pip3|uv) echo "$1: belum terpasang. Versi terbaru: acs-runtime install python" >&2 ;;
      go|gofmt)  echo "$1: belum terpasang. acs-runtime install go" >&2 ;;
      cargo|rustc|rustup) echo "$1: belum terpasang. acs-runtime install rust" >&2 ;;
      *) echo "$1: command not found — coba: pkg install $1   atau   acs-runtime apt $1" >&2 ;;
    esac
    return 127
  }
fi
