// 本物の pairMacOS を、BLEヘルパーの代役とAPIの代役だけ差し替えて最後まで動かす。
// 引数: 認証情報ディレクトリ, 代役ヘルパー。HOME はテスト用の一時ディレクトリであること。
import { createHash } from 'node:crypto';
import { copyFileSync, mkdirSync, readFileSync, chmodSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';
import { pairMacOS } from '../muse-client/src/pairing.ts';

const [directory, helper] = process.argv.slice(2) as [string, string];
if (!homedir().includes('herdr-gadget-test')) throw new Error('refusing to run with the real HOME');
// buildPairingHelper はソースのハッシュ名でキャッシュするので、そこに代役を置く。
const native = new URL('../muse-client/native/macos/', import.meta.url);
const digest = createHash('sha256').update(readFileSync(new URL('PairingHelper.swift', native)))
  .update(readFileSync(new URL('Info.plist', native))).update(process.arch).digest('hex').slice(0, 20);
const bin = join(homedir(), 'Library/Caches/muse-client/bluetooth', digest, 'Muse Pair.app/Contents/MacOS');
mkdirSync(bin, { recursive: true });
copyFileSync(helper, join(bin, 'MusePair')); chmodSync(join(bin, 'MusePair'), 0o700);

globalThis.fetch = (async (url: URL, init: RequestInit) => {
  if (String(url) !== 'https://api.muse.ai/fetch_vms') throw new Error(`unexpected request: ${url}`);
  if (new Headers(init.headers).get('authorization') !== 'Bearer synthetic-access') throw new Error('wrong token');
  return Response.json({ vm_list: [{ vm_id: 'vm', vm_url: 'https://vm.example', vm_auth_token: 'synthetic', default: true }] });
}) as typeof fetch;

await pairMacOS({ directory, sdkToken: process.env.FAKE_SDK_TOKEN, onProgress: (m) => console.log(m) });
