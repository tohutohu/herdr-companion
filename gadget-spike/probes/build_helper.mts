// muse-client の本物の buildPairingHelper でBLEヘルパーをビルドする(起動はしない)。
import { buildPairingHelper } from '../muse-client/src/pairing.ts';
console.log(await buildPairingHelper(console.log));
