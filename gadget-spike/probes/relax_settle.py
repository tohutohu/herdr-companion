"""pytest プラグイン: 再生待ちの期限(SETTLE_SECONDS)だけを延ばす。SDK本体は変更しない。"""
from musegadget import voice_call
voice_call.SETTLE_SECONDS = 1.5
