#!/usr/bin/env bash
# oldsuite.sh <proto> [port]: a round of gameplay checks for one old version on the tchest test server
P=$1; PORT=${2:-25643}
cd /c/we/legacybridge-old/test
J=/c/we/jdk-25.0.4.1+1/bin; C=/c/we/lbtest/tchest/cmd.txt; LOG=$(ls -t /c/we/lbtest/tchest/*.out | head -1)
N=o$P
run() { ECHO=1 PROTO=$P timeout 70 $J/java TestClient152.java 127.0.0.1 $PORT $N "$@" 2>&1; }
since() { tail -n +$1 $LOG | sed 's/\x1b\[[0-9;]*m//g' | sed 's/.*\]: //'; }
say() { echo "  $*"; }
echo "forceload add 0 240 16 290" >> $C; echo "kill @e[type=!player]" >> $C
echo "fill 4 71 244 12 71 254 minecraft:stone" >> $C; echo "fill 4 72 244 12 75 254 minecraft:air" >> $C
setup() { (sleep 1.5; echo "tp $N 8.5 72 248.5" >> $C; echo "gamemode survival $N" >> $C; echo "clear $N" >> $C; for c in "$@"; do echo "$c" >> $C; done) & }

echo "== proto $P"
# 1. stay 35 s (keep-alive), chat
r=$(run 35); say "stay 35s: $(echo "$r" | grep -a PROBLEMS | cut -c1-120) $(echo "$r" | grep -a -c 'joined the game') joined-msg"
sleep 4
# 2. chest: take diamonds, check the server agrees
echo "setblock 8 72 250 minecraft:air" >> $C
echo 'setblock 8 72 250 minecraft:chest[facing=south]{Items:[{Slot:0b,id:"minecraft:diamond",count:5},{Slot:1b,id:"minecraft:iron_sword",count:1}]}' >> $C
L=$(wc -l < $LOG); setup; (sleep 9; echo "data get block 8 72 250 Items" >> $C; echo "data get entity $N Inventory" >> $C) &
r=$(CHEST=8,72,250 CLICKS=0,54 run 11); sleep 1
say "chest: $(echo "$r" | grep -a -E '^OPEN' | head -1) | $(echo "$r" | grep -a PROBLEMS | cut -c1-80) | server: $(since $L | grep -a 'following' | tr '\n' ' ' | cut -c1-200)"
sleep 4
# 3. other menus
for b in furnace crafting_table dispenser enchanting_table brewing_stand anvil beacon hopper smithing_table; do
  echo "setblock 8 72 250 minecraft:air" >> $C; echo "setblock 8 72 250 minecraft:$b" >> $C
  setup; r=$(CHEST=8,72,250 run 6)
  say "$b: $(echo "$r" | grep -a '^OPEN' | head -1 | sed 's/OPEN [0-9]* //' | cut -c1-40) $(echo "$r" | grep -a '^ITEMS w[1-9]' | head -1 | grep -o '([0-9]* slots)') $(echo "$r" | grep -a PROBLEMS | grep -v '(0)' | cut -c1-100)"
  sleep 4
done
# 4. place blocks
echo "setblock 8 72 250 minecraft:air" >> $C
L=$(wc -l < $LOG); setup "give $N minecraft:dirt 5"; (sleep 7; for c in "10 72 248" "6 72 248" "8 72 246" "8 72 250"; do echo "execute if block $c minecraft:dirt run say dirt-at $c" >> $C; done) &
r=$(PLACE=1 run 9); sleep 1
say "place: $(since $L | grep -a -c 'Server\] dirt-at') of 4 placed | $(echo "$r" | grep -a PROBLEMS | cut -c1-80)"
sleep 4
# 5. die and respawn
L=$(wc -l < $LOG); setup; (sleep 5; echo "kill $N" >> $C; sleep 4; echo "data get entity $N Health" >> $C) &
r=$(run 11); sleep 1
say "death: $(echo "$r" | grep -a -c '^DEAD') dead, $(echo "$r" | grep -a -c '^RESPAWN') respawn packets, health after: $(since $L | grep -a 'following' | tail -1 | grep -o '[0-9.]*f$') | chat: $(echo "$r" | grep -a '^CHAT' | grep -o 'was killed[^,]*' | head -1)"
sleep 4
# 6. Q drop
L=$(wc -l < $LOG); setup "item replace entity $N hotbar.0 with minecraft:dirt 5"; (sleep 7; echo "data get entity $N Inventory" >> $C; echo "execute as @e[type=item] run data get entity @s Item.count" >> $C) &
r=$(DROP=2 run 9); sleep 1
say "Q: $(echo "$r" | grep -a -c '^Q') presses | server inventory: $(since $L | grep -a 'o.* has the following' | tail -1 | grep -o 'count: [0-9]*') | on the ground: $(since $L | grep -a 'Dirt has the following' | grep -o '[0-9]*$' | tr '\n' ' ')"
sleep 4
# 7. right click a cow with a bucket
L=$(wc -l < $LOG); setup "item replace entity $N hotbar.0 with minecraft:bucket" "summon cow 8.5 72 250 {NoAI:1b}"; (sleep 7; echo "data get entity $N SelectedItem" >> $C) &
r=$(RIGHT=1 ATTACK=1 ATTACKTYPE=92 run 9); sleep 1
say "milk: $(since $L | grep -a 'following' | tail -1 | grep -o 'minecraft:[a-z_]*')"
echo "kill @e[type=!player]" >> $C; sleep 4
# 8. boat: kept out, told why
L=$(wc -l < $LOG); setup "summon oak_boat 8.5 72 250"; (sleep 7; echo "data get entity $N RootVehicle" >> $C) &
r=$(RIGHT=1 ATTACK=1 FRAME=1 run 9); sleep 1
say "boat: $(echo "$r" | grep -a -c "don't work with your") message | $(since $L | grep -a 'RootVehicle\|following' | tail -1 | cut -c1-60)"
echo "kill @e[type=!player]" >> $C
