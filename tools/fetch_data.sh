#!/usr/bin/env bash
# Downloads the four original open data sources used to build dict.bin.
# Licenses include CC BY-SA 4.0 and MIT; see NOTICE.
set -euo pipefail

cd /tmp

echo "1/4 CC-CEDICT (CC BY-SA 4.0)"
curl -fL -o cedict.gz "https://www.mdbg.net/chinese/export/cedict/cedict_1_0_ts_utf-8_mdbg.txt.gz"
gunzip -f -c cedict.gz > cedict.u8

echo "2/4 mozillazg/phrase-pinyin-data (MIT)"
curl -fL -o phrase.txt "https://raw.githubusercontent.com/mozillazg/phrase-pinyin-data/master/pinyin.txt"

echo "3/4 mozillazg/pinyin-data (MIT)"
curl -fL -o chars.txt "https://raw.githubusercontent.com/mozillazg/pinyin-data/master/pinyin.txt"

echo "4/4 fxsjy/jieba dict (MIT)"
curl -fL -o jieba_dict.txt "https://raw.githubusercontent.com/fxsjy/jieba/master/jieba/dict.txt"

echo
echo "done: /tmp/cedict.u8 /tmp/phrase.txt /tmp/chars.txt /tmp/jieba_dict.txt"
