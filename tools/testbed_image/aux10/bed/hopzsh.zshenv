# ~hopzsh/.zshenv — Consolu 1.0 test bed (lane testbed10, Nov 15, 2026), on consolu-testbed-hop for user hopzsh only.
# Silent (prints nothing). While ~/.tb10/git-missing exists, PATH = ~/.tb10/nogit-bin (links to every program in /usr/bin,
# /usr/sbin, /usr/local/bin except git*) + /bin:/sbin, so `command -v git` fails = the "Git isn't installed" route (tools05 #7).
# Without the toggle file nothing changes. Toggle: touch / rm ~/.tb10/git-missing (or tools/testbed_fixtures10.sh toggle).
if [[ -e $HOME/.tb10/git-missing && -d $HOME/.tb10/nogit-bin ]]; then
  PATH=$HOME/.tb10/nogit-bin:/bin:/sbin
  export PATH
fi
