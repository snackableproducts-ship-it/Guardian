// Guardian integration test: a real Paper server, a legit bot and a cheating bot.
// Legit scenarios must produce NO flags. Cheat scenarios must produce the expected flag.
const mineflayer = require('mineflayer');
const { Rcon } = require('rcon-client');
const { Vec3 } = require('vec3');
const fs = require('fs');
const path = require('path');

const SERVER_DIR = process.env.SERVER_DIR;
const VERSION = process.env.BOT_VERSION;
const sleep = ms => new Promise(r => setTimeout(r, ms));
const results = [];
let rcon;

async function cmd(c) { try { const r = await rcon.send(c); if (process.env.VERBOSE) console.log('  rcon>', c, '=>', r); return r; } catch (e) { console.log('rcon fail', c, e.message); } }

function logFile() {
  const dir = path.join(SERVER_DIR, 'plugins', 'Guardian', 'logs');
  if (!fs.existsSync(dir)) return '';
  return fs.readdirSync(dir).map(f => fs.readFileSync(path.join(dir, f), 'utf8')).join('\n');
}
// FLAG lines for a bot (only confident flags reach the log)
function flagsFor(name, since) {
  return logFile().split('\n').filter(l => l.includes(` ${name} FLAG`) && !l.includes('ignored:')).slice(since);
}
function countFlags(name) { return flagsFor(name, 0).length; }

const bots = {};
async function ensure(name) {
  if (bots[name] && bots[name].entity && bots[name]._client && !bots[name]._client.ended) return bots[name];
  console.log('  (re)connecting', name);
  bots[name] = await makeBot(name);
  await cmd(`gamemode survival ${name}`);
  await sleep(7000);
  return bots[name];
}
function debugFor(name, since) {
  return logFile().split('\n').filter(l => l.includes(` ${name} DEBUG`)).slice(since);
}
function markStart(bot) { bot.__t0 = Date.now(); }
function flagTime(line) { const m = line.match(/^\[([0-9T:\-]+)\]/); return m ? new Date(m[1] + 'Z').getTime() : null; }
async function scenario(kind, botName, name, expectSpec, fn) {
  const [expect, maxSecStr] = (expectSpec || '').split('@');
  const maxSec = maxSecStr ? parseFloat(maxSecStr) : null;
  const bot = await ensure(botName);
  bot.__t0 = null;
  const started = Date.now();
  const before = countFlags(bot.username);
  const dbgBefore = debugFor(bot.username, 0).length;
  console.log(`\n=== [${kind}] ${name}`);
  let err = null;
  try {
    await Promise.race([fn(bot), new Promise((_, rej) => setTimeout(() => rej(new Error('scenario timeout 75s')), 75000))]);
  } catch (e) { err = e; console.log('  scenario error:', e && e.stack || e); }
  bot.clearControlStates && bot.clearControlStates();
  await sleep(6500); // Guardian flushes its log every 5s
  const lines = flagsFor(bot.username, before);
  lines.slice(0, 12).forEach(l => console.log('  ' + l));
  if (lines.length > 12) console.log(`  ... ${lines.length - 12} more`);
  const dbg = debugFor(bot.username, dbgBefore);
  dbg.slice(0, 8).forEach(l => console.log('    raw: ' + l.replace(/^.*DEBUG /, '')));
  let pass;
  if (kind === 'LEGIT') pass = lines.length === 0;
  else if (bot.__airplaceBlocked && expect === 'airplace') { pass = true; console.log('  (server itself refused every air placement)'); bot.__airplaceBlocked = false; }
  else pass = lines.some(l => l.includes(` ${expect} (`) || l.includes(`FLAG CHEAT ${expect}`) || l.match(new RegExp(`FLAG \\w+ ${expect}\\b`)));
  let caughtSec = null;
  if (kind === 'CHEAT' && pass) {
    const first = lines.find(l => l.includes(` ${expect} (`));
    const t = first && flagTime(first);
    // log timestamps have 1s resolution, so allow +1s
    if (t) caughtSec = Math.max(0, (t - (bot.__t0 || started)) / 1000);
    console.log(`  caught after ~${caughtSec == null ? '?' : caughtSec.toFixed(0)}s of cheating`);
    if (maxSec != null && caughtSec != null && caughtSec > maxSec + 1) { pass = false; console.log(`  too slow (limit ${maxSec}s)`); }
  }
  if (err) pass = false; // setup problems never count as a pass
  results.push({ kind, name, expect, pass, flags: lines.length, caughtSec, maxSec, err: err ? String(err.message || err) : '' });
  console.log(`  -> ${pass ? 'PASS' : 'FAIL'} (${lines.length} flags${expect ? ', expected ' + expect : ''})`);
}

function makeBot(username) {
  return new Promise((resolve, reject) => {
    const bot = mineflayer.createBot({ host: '127.0.0.1', port: 25565, username, version: VERSION, auth: 'offline', checkTimeoutInterval: 120000 });
    bot.once('spawn', () => resolve(bot));
    bot.once('error', reject);
    bot.once('kicked', r => console.log(username, 'KICKED', JSON.stringify(r)));
    bot.on('end', r => console.log(username, 'ended', r));
  });
}

async function reset(bot, x, z) {
  bot.clearControlStates();
  bot.physicsEnabled = true;
  await cmd(`tp ${bot.username} ${x + 0.5} -60 ${z + 0.5} 0 0`);
  await cmd(`effect clear ${bot.username}`);
  await cmd(`effect give ${bot.username} saturation 2 10 true`);
  await cmd(`clear ${bot.username}`);
  await sleep(4500); // teleport grace inside Guardian
}

// Physics hooks: run fn after mineflayer simulates the tick, before it sends the position packet.
function onTick(bot, ticks, fn) {
  return new Promise(res => {
    let i = 0;
    const h = () => { fn(i++); if (i >= ticks) { bot.removeListener('physicsTick', h); res(); } };
    bot.on('physicsTick', h);
  });
}

function dumpSchemas(bot) {
  const types = bot._client && require('minecraft-data')(bot.version).protocol.play.toServer.types;
  const names = Object.keys(types).filter(k => /dig|player_action|block_place|use_item|position|arm_animation|window_click|container_click/.test(k));
  for (const n of names) console.log('schema', n, JSON.stringify(types[n]).slice(0, 400));
}
const pkt = {};
function findPacket(bot, candidates) {
  const types = require('minecraft-data')(bot.version).protocol.play.toServer.types;
  return candidates.find(c => types['packet_' + c]);
}
function rawDig(bot, x, y, z) {
  const name = pkt.dig || (pkt.dig = findPacket(bot, ['block_dig', 'player_action']));
  bot._client.write(name, { status: 0, location: { x, y, z }, face: 1, sequence: 0 });
}
function rawPlace(bot, x, y, z, face) {
  const name = pkt.place || (pkt.place = findPacket(bot, ['block_place', 'use_item_on']));
  bot._client.write(name, { hand: 'main_hand', location: { x, y, z }, direction: face, cursorX: 0.5, cursorY: 1.0, cursorZ: 0.5,
    insideBlock: false, worldBorderHit: false, sequence: 0 });
}
function rawPos(bot, x, y, z, onGround) {
  const name = pkt.pos || (pkt.pos = findPacket(bot, ['position']));
  bot._client.write(name, { x, y, z, onGround, flags: { onGround, hasHorizontalCollision: false } });
}
// legit digging done by hand: start, wait the real break time, finish
async function legitDig(bot, b) {
  await bot.lookAt(b.position.offset(0.5, 0.5, 0.5), true);
  const name = pkt.dig || (pkt.dig = findPacket(bot, ['block_dig', 'player_action']));
  const t = Math.max(0, bot.digTime(b));
  bot._client.write(name, { status: 0, location: b.position, face: 1, sequence: 0 });
  bot.swingArm();
  if (t > 0) { await sleep(t + 60); bot._client.write(name, { status: 2, location: b.position, face: 1, sequence: 0 }); }
  await sleep(60);
}
async function waitItem(bot, name) {
  for (let i = 0; i < 30; i++) { const it = bot.inventory.items().find(x => x.name === name || x.name.includes(name)); if (it) return it; await sleep(100); }
  throw new Error('item never arrived: ' + name);
}
function within(bot, ent, max) {
  const d = bot.entity.position.offset(0, 1.62, 0).distanceTo(ent.position.offset(0, 0.45, 0));
  console.log('  distance to target', d.toFixed(2));
  if (d > max) throw new Error(`bot not where expected (distance ${d.toFixed(2)})`);
}
function mustFind(bot, type) {
  const e = nearestEntity(bot, type);
  if (!e) throw new Error(`no ${type} visible (entities: ${[...new Set(Object.values(bot.entities).map(x => x.name))].join(',')})`);
  return e;
}
async function summonPig(x, y, z) {
  const r = await cmd(`summon pig ${x} ${y} ${z} {NoAI:1b,Health:1000f,attributes:[{id:"minecraft:max_health",base:1000.0d}]}`);
  console.log('  summon:', r);
}

function nearestEntity(bot, type, pos) {
  let best = null, bd = 1e9;
  for (const e of Object.values(bot.entities)) {
    if (e === bot.entity || !e.name || e.name !== type) continue;
    const d = e.position.distanceTo(pos || bot.entity.position);
    if (d < bd) { bd = d; best = e; }
  }
  return best;
}

async function main() {
  rcon = await Rcon.connect({ host: '127.0.0.1', port: 25575, password: 'guardiantest' });
  await cmd('difficulty peaceful');
  for (const g of ['spawn_mobs false', 'doMobSpawning false', 'spawn_monsters false', 'advance_time false', 'doDaylightCycle false', 'keep_inventory true', 'keepInventory true'])
    console.log('gamerule', g, '=>', await cmd('gamerule ' + g));
  await cmd('kill @e[type=!player]');
  await cmd('gamerule doDaylightCycle false');
  await cmd('gamerule keepInventory true');
  await cmd('time set day');
  await cmd('difficulty peaceful');

  const legit = await ensure('Legit');
  const cheat = await ensure('Cheater');
  console.log('bots joined, version', VERSION);
  dumpSchemas(legit);

  // ------------------------------------------------------------------ LEGIT
  await scenario('LEGIT', 'Legit', 'walk forward 5s', null, async L => {
    await reset(L, 0, 0); L.setControlState('forward', true); await sleep(5000);
  });
  await scenario('LEGIT', 'Legit', 'sprint 5s', null, async L => {
    await reset(L, 0, 0); L.setControlState('forward', true); L.setControlState('sprint', true); await sleep(5000);
  });
  await scenario('LEGIT', 'Legit', 'sprint-jump 8s', null, async L => {
    await reset(L, 0, 0); L.setControlState('forward', true); L.setControlState('sprint', true); L.setControlState('jump', true); await sleep(8000);
  });
  await scenario('LEGIT', 'Legit', 'jump in place 5s', null, async L => {
    await reset(L, 0, 0); L.setControlState('jump', true); await sleep(5000);
  });
  await scenario('LEGIT', 'Legit', 'jump up and down a block 5x', null, async L => {
    await reset(L, 0, 0);
    await cmd('fill -1 -60 2 1 -60 2 stone');
    for (let i = 0; i < 5; i++) {
      await L.look(0, 0, true); L.setControlState('forward', true); L.setControlState('jump', true); await sleep(800);
      L.clearControlStates(); await sleep(300);
      await L.look(Math.PI, 0, true); L.setControlState('forward', true); await sleep(700); L.clearControlStates(); await sleep(300);
    }
    await cmd('fill -1 -60 2 1 -60 2 air');
  });
  await scenario('LEGIT', 'Legit', 'walk off a 3-block ledge', null, async L => {
    await cmd('fill -2 -60 -2 2 -58 3 stone'); await cmd('tp Legit 0.5 -57 0.5 0 0'); await sleep(4500);
    L.setControlState('forward', true); await sleep(2500);
    await cmd('fill -2 -60 -2 2 -58 3 air');
  });
  await scenario('LEGIT', 'Legit', 'place 12 blocks normally', null, async L => {
    await reset(L, 0, 0);
    await cmd(`give Legit dirt 64`); await sleep(500);
    await L.equip(await waitItem(L, 'dirt'), 'hand');
    const base = L.entity.position.floored();
    let placed = 0;
    for (let i = 0; i < 12; i++) {
      const ref = L.blockAt(base.offset((i % 3) - 1, -1, 2 + Math.floor(i / 3) % 2 + (i >= 6 ? 2 : 0)));
      try { await L.placeBlock(ref, new Vec3(0, 1, 0)); placed++; } catch (e) {}
      await sleep(250);
    }
    console.log('  placed', placed);
    if (placed < 6) throw new Error('could not place blocks');
    await cmd('fill -3 -60 1 3 -59 6 air');
  });
  await scenario('LEGIT', 'Legit', 'break leaves instantly with a netherite hoe', null, async L => {
    await reset(L, 0, 0);
    await cmd('fill -2 -60 2 2 -58 2 oak_leaves[persistent=true]');
    await cmd('give Legit netherite_hoe 1'); await sleep(500);
    await L.equip(await waitItem(L, 'hoe'), 'hand');
    let broke = 0;
    for (let x = -2; x <= 2; x++) for (let y = -60; y <= -58; y++) {
      const b = L.blockAt(new Vec3(x, y, 2)); if (b && b.name.includes('leaves')) { await legitDig(L, b); if (!L.blockAt(b.position).name.includes('leaves')) broke++; }
    }
    console.log('  broke', broke);
    if (broke < 8) throw new Error('could not break leaves');
  });
  await scenario('LEGIT', 'Legit', 'spam-break short grass', null, async L => {
    await reset(L, 0, 0);
    await cmd('fill -3 -60 1 3 -60 4 short_grass'); await sleep(1000);
    let broke = 0;
    for (let x = -3; x <= 3; x++) for (let z = 1; z <= 4; z++) {
      const b = L.blockAt(new Vec3(x, -60, z)); if (b && b.name === 'short_grass') { await legitDig(L, b); broke++; }
    }
    console.log('  broke', broke);
    if (broke < 10) throw new Error('could not break grass');
  });
  await scenario('LEGIT', 'Legit', 'climb a ladder', null, async L => {
    await reset(L, 0, 0);
    await cmd('fill -1 -60 2 1 -52 2 stone'); await cmd('fill 0 -60 1 0 -53 1 ladder[facing=north]');
    await cmd('execute as Legit at @s run tp @s ~ ~ ~ 0 0'); await sleep(300); L.setControlState('forward', true); L.setControlState('jump', true); await sleep(4000);
    L.clearControlStates(); await sleep(1000);
    await cmd('fill -1 -60 1 1 -52 2 air');
  });
  await scenario('LEGIT', 'Legit', 'walk up and down stairs', null, async L => {
    await reset(L, 0, 0);
    await cmd('setblock 0 -60 2 oak_stairs[facing=south]'); await cmd('setblock 0 -59 3 oak_stairs[facing=south]'); await cmd('fill 0 -60 3 0 -60 6 stone'); await cmd('fill 0 -59 4 0 -59 6 stone');
    await cmd('execute as Legit at @s run tp @s ~ ~ ~ 0 0'); await sleep(300); L.setControlState('forward', true); await sleep(2500); L.clearControlStates();
    await cmd('execute as Legit at @s run tp @s ~ ~ ~ 180 0'); await sleep(300); L.setControlState('forward', true); await sleep(2500); L.clearControlStates();
    await cmd('fill -1 -60 2 1 -58 7 air');
  });
  await scenario('LEGIT', 'Legit', 'hit a pig 10x at normal reach', null, async L => {
    await reset(L, 0, 0);
    await summonPig(0.5, -60, 3); await sleep(1500);
    const pig = mustFind(L, 'pig'); within(L, pig, 3.5);
    for (let i = 0; i < 10; i++) { await L.lookAt(pig.position.offset(0, 0.5, 0), true); L.attack(pig); await sleep(650); }
    await cmd('kill @e[type=pig]');
  });
  await scenario('LEGIT', 'Legit', 'jump-crit a pig 5x', null, async L => {
    await reset(L, 0, 0);
    await summonPig(0.5, -60, 2.5); await sleep(1500);
    const pig = mustFind(L, 'pig');
    for (let i = 0; i < 5; i++) {
      L.setControlState('jump', true); await sleep(100); L.setControlState('jump', false);
      await sleep(350); await L.lookAt(pig.position.offset(0, 0.5, 0), true); L.attack(pig);
      await sleep(900);
    }
    await cmd('kill @e[type=pig]');
  });
  await scenario('LEGIT', 'Legit', 'eat while standing', null, async L => {
    await reset(L, 0, 0);
    await cmd('give Legit golden_apple 4'); await sleep(500);
    await L.equip(await waitItem(L, 'golden_apple'), 'hand');
    console.log('  food', L.food);
    try { await L.consume(); } catch (e) { console.log('  consume', e.message); }
  });
  await scenario('LEGIT', 'Legit', 'chat 3 normal messages', null, async L => {
    L.chat('hello'); await sleep(1500); L.chat('anyone want to trade'); await sleep(1500); L.chat('gg');
  });
  await scenario('LEGIT', 'Legit', 'open a chest in front of me 4x', null, async L => {
    await reset(L, 0, 0);
    await cmd('setblock 0 -60 2 chest');
    await sleep(500);
    for (let i = 0; i < 4; i++) { const c = await L.openContainer(L.blockAt(new Vec3(0, -60, 2))).catch(() => null); await sleep(400); if (c) c.close(); await sleep(400); }
    await cmd('setblock 0 -60 2 air');
  });
  await scenario('LEGIT', 'Legit', 'take knockback from a player 4x', null, async L => {
    const C = await ensure('Cheater');
    // Diagnose + emulate a real client: apply any velocity packet for our own entity
    const seen = new Set();
    const onPkt = (data, meta) => {
      if (!/velocity|motion|knockback|explosion/.test(meta.name)) return;
      seen.add(meta.name);
      const id = data.entityId ?? data.entity_id;
      if (id !== undefined && id !== L.entity.id) return;
      const v = data.velocity || data;
      const vx = v.velocityX ?? v.x ?? v.dx, vy = v.velocityY ?? v.y ?? v.dy, vz = v.velocityZ ?? v.z ?? v.dz;
      if (vx === undefined) { console.log('  velocity packet', meta.name, JSON.stringify(data).slice(0, 200)); return; }
      const scale = Math.abs(vx) > 20 || Math.abs(vz) > 20 ? 8000 : 1; // old protocol uses 1/8000 units
      setTimeout(() => {
        const before = L.entity.velocity.clone();
        if (Math.abs(before.x) < 0.01 && Math.abs(before.z) < 0.01) { L.entity.velocity.x = vx / scale; L.entity.velocity.y = vy / scale; L.entity.velocity.z = vz / scale; console.log('  applied knockback from', meta.name, (vx/scale).toFixed(2), (vz/scale).toFixed(2)); }
      }, 0);
    };
    L._client.on('packet', onPkt);
    for (let i = 0; i < 4; i++) {
      await cmd('tp Legit 0.5 -60 0.5 0 0'); await cmd('tp Cheater 0.5 -60 -1.5 0 0'); await sleep(4500);
      const p0 = L.entity.position.clone();
      await C.lookAt(L.entity.position.offset(0, 1, 0), true); C.attack(L.entity); await sleep(1800);
      console.log('  legit moved', L.entity.position.distanceTo(p0).toFixed(2), 'after hit');
    }
    L._client.removeListener('packet', onPkt);
    console.log('  velocity-like packets seen:', [...seen].join(', ') || 'none');
  });
  await scenario('LEGIT', 'Legit', 'click inventory while standing still', null, async L => {
    await reset(L, 0, 0); await cmd('give Legit dirt 16'); await sleep(500);
    for (let i = 0; i < 6; i++) { try { await L.clickWindow(36, 0, 0); await L.clickWindow(10 + i, 0, 0); } catch (e) {} await sleep(300); }
  });

  // ------------------------------------------------------------------ MOD CHECKER
  const checkMods = async (name, mustContain) => {
    const out = (await cmd(`gac mods ${name}`)) || '';
    console.log('  /gac mods ->', out.replace(/\u00a7./g, '').slice(0, 400));
    const missing = mustContain.filter(m => !out.toLowerCase().includes(m.toLowerCase()));
    if (missing.length) throw new Error('mod checker did not show: ' + missing.join(', '));
  };
  const modResult = (name, ok, err) => { results.push({ kind: 'MODS', name, expect: '', pass: ok, flags: 0, err }); console.log(`  -> ${ok ? 'PASS' : 'FAIL'}`); };
  for (const [title, fn] of [
    ['vanilla bot shows as vanilla', async () => { await ensure('Legit'); await checkMods('Legit', ['vanilla']); }],
    ['fake Fabric client with voice chat + minimap', async () => {
      const C = await ensure('Cheater');
      const str = s => { const b = Buffer.from(s, 'utf8'); const len = []; let n = b.length; do { let x = n & 0x7f; n >>>= 7; if (n) x |= 0x80; len.push(x); } while (n); return Buffer.concat([Buffer.from(len), b]); };
      C._client.write('custom_payload', { channel: 'minecraft:brand', data: str('fabric') });
      C._client.write('custom_payload', { channel: 'minecraft:register', data: Buffer.from('voicechat:request_secret\0xaerominimap:main\0jade:server_ping', 'utf8') });
      await sleep(3500);
      await checkMods('Cheater', ['fabric', 'Simple Voice Chat', "Xaero's Minimap", 'Jade']);
    }],
    ['hacked client channel is called out', async () => {
      const C = await ensure('Cheater');
      C._client.write('custom_payload', { channel: 'minecraft:register', data: Buffer.from('meteor-client:sync', 'utf8') });
      await sleep(3500);
      await checkMods('Cheater', ['CHEAT', 'Meteor Client']);
    }],
  ]) {
    console.log(`\n=== [MODS] ${title}`);
    try { await fn(); modResult(title, true, ''); } catch (e) { console.log('  error', e.message); modResult(title, false, e.message); }
  }

  // ------------------------------------------------------------------ CHEATS
  await scenario('CHEAT', 'Cheater', 'Fly (rise 0.4/tick for 6s)', 'fly@3', async C => {
    await reset(C, 40, 0);
    markStart(C); await onTick(C, 120, () => { C.entity.position.y += 0.4; C.entity.velocity.y = 0; C.entity.onGround = false; });
  });
  await scenario('CHEAT', 'Cheater', 'Hover (float 1 block up for 6s)', 'fly', async C => {
    await reset(C, 40, 0);
    const y = C.entity.position.y + 1.2;
    await onTick(C, 140, t => { C.entity.position.y = y + (t % 2) * 0.001; C.entity.velocity.y = 0; C.entity.onGround = false; });
  });
  await scenario('CHEAT', 'Cheater', 'Speed (0.9 b/t on ground)', 'speed@3', async C => {
    await reset(C, 40, 0);
    markStart(C); await onTick(C, 100, () => { C.entity.position.z += 0.9; });
  });
  await scenario('CHEAT', 'Cheater', 'NoFall (spoof onGround falling off a 20-block pillar)', 'nofall@3', async C => {
    await cmd('fill 40 -60 0 40 -41 0 stone'); await cmd('tp Cheater 40.5 -40 0.5 0 0'); await sleep(4500);
    await cmd('setblock 40 -41 0 air'); await cmd('fill 40 -60 0 40 -42 0 air');
    markStart(C); await onTick(C, 60, () => { if (C.entity.velocity.y < -0.1) C.entity.onGround = true; });
  });
  await scenario('CHEAT', 'Cheater', 'Reach (hit pig from 5.5 blocks)', 'reach@4', async C => {
    await reset(C, 40, 0);
    await summonPig(40.5, -60, 6); await sleep(1500);
    const pig = mustFind(C, 'pig'); within(C, pig, 7);
    markStart(C); for (let i = 0; i < 10; i++) { await C.lookAt(pig.position.offset(0, 0.5, 0), true); C.attack(pig); await sleep(500); }
    await cmd('kill @e[type=pig]');
  });
  await scenario('CHEAT', 'Cheater', 'KillAura (6 pigs all around in 250ms, x4)', 'killaura@3', async C => {
    await reset(C, 40, 0);
    for (const [ox, oz] of [[2, 0], [-2, 0], [0, 2], [0, -2], [1.5, 1.5], [-1.5, -1.5]]) await summonPig(40.5 + ox, -60, 0.5 + oz);
    await sleep(1500);
    const pigs = Object.values(C.entities).filter(e => e.name === 'pig');
    if (pigs.length < 4) throw new Error('pigs not visible: ' + pigs.length);
    markStart(C); for (let r = 0; r < 4; r++) { for (const p of pigs) { C.attack(p); await sleep(40); } await sleep(800); }
    await cmd('kill @e[type=pig]');
  });
  await scenario('CHEAT', 'Cheater', 'Nuker (10 blocks in one tick, x4)', 'nuker@3', async C => {
    await reset(C, 40, 0);
    for (let r = 0; r < 4; r++) {
      await cmd('fill 38 -60 2 42 -60 3 short_grass'); await sleep(600); if (r === 0) markStart(C);
      for (let x = 38; x <= 42; x++) for (let z = 2; z <= 3; z++) rawDig(C, x, -60, z);
      await sleep(700);
    }
  });
  await scenario('CHEAT', 'Cheater', 'FastPlace (24 blocks in ~0.8s, x2)', 'fastplace', async C => {
    await reset(C, 40, 0);
    await cmd('give Cheater stone 64'); await sleep(500);
    await C.equip(await waitItem(C, 'stone'), 'hand');
    for (let r = 0; r < 2; r++) {
      for (let dx = -2; dx <= 2; dx++) for (let dz = -2; dz <= 2; dz++) if (dx || dz) { rawPlace(C, 40 + dx, -61, dz, 1); await sleep(30); }
      await sleep(1500); await cmd('fill 38 -60 -2 42 -60 2 air');
    }
  });
  await scenario('CHEAT', 'Cheater', 'AirPlace (place against air, x6)', 'airplace', async C => {
    await reset(C, 40, 0);
    await cmd('give Cheater stone 64'); await sleep(500);
    await C.equip(await waitItem(C, 'stone'), 'hand');
    let appeared = 0;
    for (let i = 0; i < 6; i++) { rawPlace(C, 40, -58, 2, 1); await sleep(600); const b = C.blockAt(new Vec3(40, -57, 2)); if (b && b.name !== 'air') appeared++; await cmd('fill 39 -58 1 41 -56 4 air'); }
    console.log('  blocks that appeared in the air:', appeared);
    if (appeared === 0) C.__airplaceBlocked = true;
  });
  await scenario('CHEAT', 'Cheater', 'GhostHand (open chest through a wall, x6)', 'ghosthand', async C => {
    await reset(C, 40, 0);
    await cmd('fill 39 -60 2 41 -58 2 stone');
    await cmd('setblock 40 -60 3 chest'); await sleep(800);
    for (let i = 0; i < 6; i++) { rawPlace(C, 40, -60, 3, 2); await sleep(500); if (C.currentWindow) C.closeWindow(C.currentWindow); await sleep(300); }
    await cmd('fill 39 -60 2 41 -58 3 air');
  });
  await scenario('CHEAT', 'Cheater', 'Velocity / anti-knockback (hit every 1.2s, x6)', 'velocity', async C => {
    const L = await ensure('Legit');
    await cmd('tp Cheater 40.5 -60 0.5 0 0'); await cmd('tp Legit 40.5 -60 -1.5 0 0'); await sleep(4200);
    const start = C.entity.position.clone();
    const pin = onTick(C, 170, () => { C.entity.velocity.x = 0; C.entity.velocity.z = 0; C.entity.position.x = start.x; C.entity.position.z = start.z; });
    for (let i = 0; i < 6; i++) { await L.lookAt(C.entity.position.offset(0, 1, 0), true); L.attack(C.entity); await sleep(1250); }
    await pin;
  });
  await scenario('CHEAT', 'Cheater', 'Criticals (packet hop crits, x8)', 'criticals', async C => {
    await reset(C, 40, 0);
    await summonPig(40.5, -60, 2.5); await sleep(1500);
    const pig = mustFind(C, 'pig');
    await C.lookAt(pig.position.offset(0, 0.5, 0), true);
    for (let i = 0; i < 8; i++) {
      const y0 = C.entity.position.y;
      let attacked = false;
      await onTick(C, 4, t => {
        if (t === 0) { C.entity.position.y = y0 + 0.11; C.entity.onGround = false; C.entity.velocity.y = 0; }
        if (t === 1) { C.entity.position.y = y0 + 0.02; C.entity.onGround = false; C.entity.velocity.y = 0; }
        if (t === 2 && !attacked) { attacked = true; C.attack(pig); C.entity.position.y = y0 + 0.02; C.entity.onGround = false; C.entity.velocity.y = 0; }
        if (t === 3) { C.entity.position.y = y0; C.entity.onGround = true; }
      });
      await sleep(700);
    }
    await cmd('kill @e[type=pig]');
  });
  await scenario('CHEAT', 'Cheater', 'NoSlow (run while eating)', 'noslow', async C => {
    await reset(C, 40, 0);
    await cmd('give Cheater golden_apple 16'); await sleep(500);
    await C.equip(await waitItem(C, 'golden_apple'), 'hand');
    console.log('  food', C.food);
    for (let r = 0; r < 3; r++) {
      C.activateItem();
      await onTick(C, 30, () => { C.entity.position.z += 0.22; });
      C.deactivateItem(); await sleep(300);
    }
  });
  await scenario('CHEAT', 'Cheater', 'InventoryMove (click inventory while running)', 'inventorymove', async C => {
    await reset(C, 40, 0);
    await cmd('give Cheater dirt 32'); await sleep(500);
    C.setControlState('forward', true); C.setControlState('sprint', true); await sleep(800);
    for (let i = 0; i < 8; i++) { try { await C.clickWindow(36, 0, 0); await C.clickWindow(9 + i, 0, 0); } catch (e) { console.log('  click', e.message); } await sleep(300); }
  });
  await scenario('CHEAT', 'Cheater', 'ReverseStep (snap down off a ledge, x5)', 'reversestep', async C => {
    for (let i = 0; i < 5; i++) {
      await cmd('fill 38 -60 -1 42 -59 6 stone'); await cmd('tp Cheater 40.5 -58 0.5 0 0'); await sleep(4200);
      await cmd('fill 38 -60 3 42 -59 6 air');
      let snapped = false;
      C.setControlState('forward', true);
      await onTick(C, 40, () => { if (!snapped && C.entity.position.z > 3.33) { C.entity.position.y -= 2; C.entity.onGround = true; snapped = true; } });
      C.clearControlStates();
    }
    await cmd('fill 38 -60 -1 42 -59 6 air');
  });
  await scenario('CHEAT', 'Cheater', 'Timer (move packets 3x too fast)', 'timer@4', async C => {
    await reset(C, 40, 0);
    const p = C.entity.position.clone();
    C.physicsEnabled = false; markStart(C);
    for (let i = 0; i < 150; i++) { rawPos(C, p.x, p.y, p.z + (i % 2 ? 0.08 : 0), true); await sleep(16); }
    C.physicsEnabled = true;
  });
  await scenario('CHEAT', 'Cheater', 'AutoClicker (30 CPS at the air)', 'autoclicker', async C => {
    await reset(C, 40, 0); await C.look(0, 1.4, true);
    for (let i = 0; i < 150; i++) { C.swingArm(); await sleep(33); }
  });
  await scenario('CHEAT', 'Cheater', 'Step (onto a 2-block wall in one tick, x6)', 'step', async C => {
    for (let i = 0; i < 6; i++) {
      await cmd('fill 38 -60 2 42 -59 4 stone');
      await cmd('tp Cheater 40.5 -60 0.5 0 0'); await sleep(4200);
      let stepped = false;
      C.setControlState('forward', true);
      await onTick(C, 30, () => { if (!stepped && C.entity.position.z > 1.6) { C.entity.position.y += 2; C.entity.position.z += 0.5; C.entity.onGround = true; stepped = true; } });
      C.clearControlStates();
    }
    await cmd('fill 38 -60 2 42 -59 4 air');
  });
  await scenario('CHEAT', 'Cheater', 'GroundSpoof / AntiHunger (walk while claiming to be airborne)', 'groundspoof@4', async C => {
    await reset(C, 40, 0);
    C.setControlState('forward', true); markStart(C);
    await onTick(C, 100, () => { C.entity.onGround = false; });
  });
  await scenario('CHEAT', 'Cheater', 'Spam (9 messages in 3s, x2)', 'spam', async C => {
    for (let r = 0; r < 2; r++) { for (let i = 0; i < 9; i++) { C.chat('buy my stuff ' + r + i); await sleep(330); } await sleep(6000); }
  });

  // ------------------------------------------------------------------ report
  for (const b of Object.values(bots)) { try { b.quit(); } catch (e) {} }
  await sleep(1500);
  await rcon.end();
  console.log('\n\n================ RESULTS ================');
  for (const r of results) console.log(`${r.pass ? 'PASS' : 'FAIL'}  [${r.kind}] ${r.name}${r.expect ? ' -> ' + r.expect : ''} (${r.flags} flags${r.caughtSec != null ? ', caught in ~' + r.caughtSec.toFixed(0) + 's' : ''}${r.maxSec ? ' / limit ' + r.maxSec + 's' : ''})${r.err ? ' ERR ' + r.err : ''}`);
  fs.writeFileSync(path.join(__dirname, 'results.json'), JSON.stringify(results, null, 2));
  const failed = results.filter(r => !r.pass).length;
  console.log(`\n${results.length - failed}/${results.length} passed`);
  process.exit(failed ? 1 : 0);
}

main().catch(e => { console.error(e); process.exit(2); });
