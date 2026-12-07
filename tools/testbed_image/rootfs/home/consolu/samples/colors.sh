#!/bin/bash
# 256-color + truecolor test
for i in $(seq 0 255); do printf '\e[48;5;%sm %3s \e[0m' "$i" "$i"; [ $(((i+1)%16)) -eq 0 ] && echo; done
for i in $(seq 0 6 255); do printf '\e[48;2;%s;%s;%sm \e[0m' "$i" $((255-i)) 128; done; echo
printf '\e[1mbold\e[0m \e[3mitalic\e[0m \e[4munderline\e[0m \e[7mreverse\e[0m \e[9mstrike\e[0m\n'
