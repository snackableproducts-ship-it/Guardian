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

async function scenario(kind, bot, name, expect, fn) {
  const before = countFlags(bot.username);
  console.log(`\n=== [${kind}] ${name}`);
  let err = null;
  try { await fn(); } catch (e) { err = e; console.log('  scenario error:', e && e.stack || e); }
  await sleep(6500); // Guardian flushes its log every 5s
  const lines = flagsFor(bot.username, before);
  lines.forEach(l => console.log('  ' + l));
  let pass;
  if (kind === 'LEGIT') pass = lines.length === 0;
  else pass = lines.some(l => l.includes(` ${expect} (`) || l.includes(`FLAG CHEAT ${expect}`) || l.match(new RegExp(`FLAG \\w+ ${expect}\\b`)));
  if (err && kind === 'CHEAT' && !pass) pass = false;
  results.push({ kind, name, expect, pass, flags: lines.length, err: err ? String(err.message || err) : '' });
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
  await cmd('gamerule doMobSpawning false');
  await cmd('gamerule doDaylightCycle false');
  await cmd('gamerule keepInventory true');
  await cmd('time set day');
  await cmd('difficulty easy');

  const legit = await makeBot('Legit');
  await sleep(1500);
  const cheat = await makeBot('Cheater');
  for (const b of ['Legit', 'Cheater']) { await cmd(`gamemode survival ${b}`); }
  console.log('bots joined, version', VERSION);
  await sleep(8000); // join grace

  // ------------------------------------------------------------------ LEGIT
  const L = legit;
  await scenario('LEGIT', L, 'walk forward 5s', null, async () => {
    await reset(L, 0, 0); L.setControlState('forward', true); await sleep(5000); L.clearControlStates();
  });
  await scenario('LEGIT', L, 'sprint 5s', null, async () => {
    await reset(L, 0, 0); L.setControlState('forward', true); L.setControlState('sprint', true); await sleep(5000); L.clearControlStates();
  });
  await scenario('LEGIT', L, 'sprint-jump 8s', null, async () => {
    await reset(L, 0, 0); L.setControlState('forward', true); L.setControlState('sprint', true); L.setControlState('jump', true); await sleep(8000); L.clearControlStates();
  });
  await scenario('LEGIT', L, 'jump in place 5s', null, async () => {
    await reset(L, 0, 0); L.setControlState('jump', true); await sleep(5000); L.clearControlStates();
  });
  await scenario('LEGIT', L, 'jump on/off a block 5x', null, async () => {
    await reset(L, 0, 0);
    await cmd('fill 0 -61 2 0 -61 2 stone');
    for (let i = 0; i < 5; i++) {
      L.setControlState('forward', true); L.setControlState('jump', true); await sleep(700);
      L.clearControlStates(); await sleep(300);
      await L.look(Math.PI, 0, true); L.setControlState('forward', true); await sleep(600); L.clearControlStates(); await L.look(0, 0, true); await sleep(300);
    }
  });
  await scenario('LEGIT', L, 'place 12 blocks normally', null, async () => {
    await reset(L, 0, 0);
    await cmd(`give Legit dirt 64`); await sleep(500);
    await L.equip(L.inventory.items().find(i => i.name === 'dirt'), 'hand');
    const base = L.entity.position.floored();
    for (let i = 0; i < 12; i++) {
      const ref = L.blockAt(base.offset((i % 3) - 1, -1, 2 + Math.floor(i / 3) % 2));
      try { await L.placeBlock(ref, new Vec3(0, 1, 0)); } catch (e) {}
      await sleep(250);
    }
  });
  await scenario('LEGIT', L, 'break leaves fast with efficiency hoe', null, async () => {
    await reset(L, 0, 0);
    await cmd('fill -2 -60 2 2 -58 4 oak_leaves[persistent=true]');
    await cmd('give Legit netherite_hoe[enchantments={efficiency:5}] 1'); await sleep(500);
    await L.equip(L.inventory.items().find(i => i.name.includes('hoe')), 'hand');
    for (let x = -2; x <= 2; x++) for (let y = -60; y <= -58; y++) {
      const b = L.blockAt(new Vec3(x, y, 2)); if (b && b.name.includes('leaves')) { try { await L.dig(b, true); } catch (e) {} }
    }
  });
  await scenario('LEGIT', L, 'spam-break short grass', null, async () => {
    await reset(L, 0, 0);
    await cmd('fill -3 -60 1 3 -60 4 short_grass');
    for (let x = -3; x <= 3; x++) for (let z = 1; z <= 4; z++) {
      const b = L.blockAt(new Vec3(x, -60, z)); if (b && b.name === 'short_grass') { try { await L.dig(b, true); } catch (e) {} }
    }
  });
  await scenario('LEGIT', L, 'hit a pig 10x at normal reach', null, async () => {
    await reset(L, 0, 0);
    await cmd('summon pig 0.5 -60 3 {NoAI:1b,Invulnerable:0b,Health:1000f,attributes:[{id:"minecraft:max_health",base:1000}]}');
    await sleep(1500);
    const pig = nearestEntity(L, 'pig');
    for (let i = 0; i < 10; i++) { if (pig) { await L.lookAt(pig.position.offset(0, 0.5, 0), true); L.attack(pig); } await sleep(650); }
    await cmd('kill @e[type=pig]');
  });
  await scenario('LEGIT', L, 'jump-crit a pig 5x', null, async () => {
    await reset(L, 0, 0);
    await cmd('summon pig 0.5 -60 2.5 {NoAI:1b,Health:1000f,attributes:[{id:"minecraft:max_health",base:1000}]}');
    await sleep(1500);
    const pig = nearestEntity(L, 'pig');
    for (let i = 0; i < 5; i++) {
      L.setControlState('jump', true); await sleep(100); L.setControlState('jump', false);
      await sleep(350); if (pig) { await L.lookAt(pig.position.offset(0, 0.5, 0), true); L.attack(pig); }
      await sleep(900);
    }
    await cmd('kill @e[type=pig]');
  });
  await scenario('LEGIT', L, 'eat while standing', null, async () => {
    await reset(L, 0, 0);
    await cmd('effect give Legit hunger 3 200 true'); await sleep(3500);
    await cmd('give Legit bread 8'); await sleep(500);
    await L.equip(L.inventory.items().find(i => i.name === 'bread'), 'hand');
    try { await L.consume(); } catch (e) {}
  });
  await scenario('LEGIT', L, 'chat 3 normal messages', null, async () => {
    L.chat('hello'); await sleep(1500); L.chat('anyone want to trade'); await sleep(1500); L.chat('gg');
  });
  await scenario('LEGIT', L, 'open chest in front of me', null, async () => {
    await reset(L, 0, 0);
    await cmd('setblock 0 -60 2 chest');
    await sleep(500);
    for (let i = 0; i < 4; i++) { const c = await L.openContainer(L.blockAt(new Vec3(0, -60, 2))).catch(() => null); await sleep(400); if (c) c.close(); await sleep(400); }
  });
  await scenario('LEGIT', L, 'take knockback from a player', null, async () => {
    await reset(L, 0, 0);
    await cmd('tp Cheater 0.5 -60 -1.5 0 0'); await sleep(4500);
    for (let i = 0; i < 4; i++) {
      await cheat.lookAt(L.entity.position.offset(0, 1, 0), true); cheat.attack(L.entity); await sleep(1500);
      await cmd('tp Legit 0.5 -60 0.5 0 0'); await sleep(4000);
    }
  });

  // ------------------------------------------------------------------ CHEATS
  const C = cheat;
  await scenario('CHEAT', C, 'Fly (rise 0.4/tick for 6s)', 'fly', async () => {
    await reset(C, 40, 0);
    await onTick(C, 120, () => { C.entity.position.y += 0.4; C.entity.velocity.y = 0; C.entity.onGround = false; });
  });
  await scenario('CHEAT', C, 'Speed (0.9 b/t on ground)', 'speed', async () => {
    await reset(C, 40, 0);
    await onTick(C, 100, () => { C.entity.position.z += 0.9; });
  });
  await scenario('CHEAT', C, 'NoFall (spoof onGround while falling)', 'nofall', async () => {
    await reset(C, 40, 0);
    await cmd('tp Cheater 40.5 -20 0.5'); await sleep(300);
    await onTick(C, 60, () => { if (C.entity.velocity.y < -0.1) C.entity.onGround = true; });
  });
  await scenario('CHEAT', C, 'Reach (hit pig from 6 blocks)', 'reach', async () => {
    await reset(C, 40, 0);
    await cmd('summon pig 40.5 -60 6.5 {NoAI:1b,Health:1000f,attributes:[{id:"minecraft:max_health",base:1000}]}'); await sleep(1500);
    const pig = nearestEntity(C, 'pig');
    for (let i = 0; i < 10; i++) { if (pig) { await C.lookAt(pig.position.offset(0, 0.5, 0), true); C.attack(pig); } await sleep(500); }
    await cmd('kill @e[type=pig]');
  });
  await scenario('CHEAT', C, 'KillAura (6 pigs all around in 250ms, x4)', 'killaura', async () => {
    await reset(C, 40, 0);
    const offs = [[2, 0], [-2, 0], [0, 2], [0, -2], [1.5, 1.5], [-1.5, -1.5]];
    for (const [ox, oz] of offs) await cmd(`summon pig ${40.5 + ox} -60 ${0.5 + oz} {NoAI:1b,Health:1000f,attributes:[{id:"minecraft:max_health",base:1000}]}`);
    await sleep(1500);
    const pigs = Object.values(C.entities).filter(e => e.name === 'pig');
    for (let r = 0; r < 4; r++) { for (const p of pigs) { C.attack(p); await sleep(40); } await sleep(800); }
    await cmd('kill @e[type=pig]');
  });
  await scenario('CHEAT', C, 'Nuker (8 blocks in one tick, x4)', 'nuker', async () => {
    await reset(C, 40, 0);
    for (let r = 0; r < 4; r++) {
      await cmd('fill 38 -60 2 42 -60 3 short_grass'); await sleep(600);
      for (let x = 38; x <= 42; x++) for (let z = 2; z <= 3; z++) {
        try { C._client.write('block_dig', { status: 0, location: { x, y: -60, z }, face: 1, sequence: 0 }); } catch (e) { console.log('dig write', e.message); }
      }
      await sleep(700);
    }
  });
  await scenario('CHEAT', C, 'FastPlace (25 blocks in ~1s)', 'fastplace', async () => {
    await reset(C, 40, 0);
    await cmd('give Cheater stone 64'); await sleep(500);
    await C.equip(C.inventory.items().find(i => i.name === 'stone'), 'hand');
    const base = C.entity.position.floored();
    const refs = [];
    for (let dx = -2; dx <= 2; dx++) for (let dz = -2; dz <= 2; dz++) if (dx || dz) refs.push(C.blockAt(base.offset(dx, -1, dz)));
    for (let r = 0; r < 2; r++) {
      for (const ref of refs) { C._genericPlace(ref, new Vec3(0, 1, 0), {}).catch(() => {}); await sleep(35); }
      await sleep(1500); await cmd('fill 38 -60 -2 42 -60 2 air');
    }
  });
  await scenario('CHEAT', C, 'AirPlace (place against air, x6)', 'airplace', async () => {
    await reset(C, 40, 0);
    await cmd('give Cheater stone 64'); await sleep(500);
    await C.equip(C.inventory.items().find(i => i.name === 'stone'), 'hand');
    for (let i = 0; i < 6; i++) {
      const air = C.blockAt(new Vec3(40, -57, 2 + i % 2));
      try { await C._genericPlace(air, new Vec3(0, 1, 0), {}); } catch (e) {}
      await sleep(600); await cmd('fill 39 -57 1 41 -55 4 air');
    }
  });
  await scenario('CHEAT', C, 'GhostHand (open chest through a wall, x5)', 'ghosthand', async () => {
    await reset(C, 40, 0);
    await cmd('fill 39 -60 2 41 -58 2 stone');
    await cmd('setblock 40 -60 3 chest'); await sleep(800);
    for (let i = 0; i < 6; i++) { try { await C.activateBlock(C.blockAt(new Vec3(40, -60, 3))); } catch (e) {} await sleep(500); C.closeWindow && C.currentWindow && C.closeWindow(C.currentWindow); await sleep(300); }
    await cmd('fill 39 -60 2 41 -58 3 air');
  });
  await scenario('CHEAT', C, 'Velocity / anti-knockback (x5)', 'velocity', async () => {
    await reset(C, 40, 0);
    await cmd('tp Legit 40.5 -60 -1.5 0 0'); await sleep(4500);
    for (let i = 0; i < 5; i++) {
      const start = C.entity.position.clone();
      const pin = onTick(C, 25, () => { C.entity.velocity.x = 0; C.entity.velocity.z = 0; C.entity.position.x = start.x; C.entity.position.z = start.z; });
      await L.lookAt(C.entity.position.offset(0, 1, 0), true); L.attack(C.entity);
      await pin; await sleep(800);
    }
  });
  await scenario('CHEAT', C, 'Criticals (packet hop crits, x8)', 'criticals', async () => {
    await reset(C, 40, 0);
    await cmd('summon pig 40.5 -60 2.5 {NoAI:1b,Health:1000f,attributes:[{id:"minecraft:max_health",base:1000}]}'); await sleep(1500);
    const pig = nearestEntity(C, 'pig');
    await C.lookAt(pig.position.offset(0, 0.5, 0), true);
    for (let i = 0; i < 8; i++) {
      const y0 = C.entity.position.y;
      await onTick(C, 3, t => {
        if (t === 0) { C.entity.position.y = y0 + 0.11; C.entity.onGround = false; C.entity.velocity.y = 0; }
        if (t === 1) { C.entity.position.y = y0 + 0.01; C.entity.onGround = false; C.entity.velocity.y = 0; }
        if (t === 2) { C.entity.position.y = y0; C.entity.onGround = true; }
      });
      // attack happened while "falling"
      C.attack(pig); await sleep(700);
    }
    await cmd('kill @e[type=pig]');
  });
  await scenario('CHEAT', C, 'NoSlow (sprint while eating)', 'noslow', async () => {
    await reset(C, 40, 0);
    await cmd('effect give Cheater hunger 4 200 true'); await sleep(4200);
    await cmd('give Cheater cooked_beef 16'); await sleep(500);
    await C.equip(C.inventory.items().find(i => i.name === 'cooked_beef'), 'hand');
    for (let r = 0; r < 3; r++) {
      C.activateItem();
      await onTick(C, 30, () => { const yaw = C.entity.yaw; C.entity.position.x += -Math.sin(yaw) * 0.25; C.entity.position.z += -Math.cos(yaw) * 0.25; });
      C.deactivateItem(); await sleep(300);
    }
  });
  await scenario('CHEAT', C, 'InventoryMove (click inventory while running)', 'inventorymove', async () => {
    await reset(C, 40, 0);
    await cmd('give Cheater dirt 32'); await sleep(500);
    C.setControlState('forward', true); C.setControlState('sprint', true); await sleep(800);
    for (let i = 0; i < 8; i++) { try { await C.clickWindow(36, 0, 0); await C.clickWindow(9 + i, 0, 0); } catch (e) {} await sleep(300); }
    C.clearControlStates();
  });
  await scenario('CHEAT', C, 'ReverseStep (snap down off a ledge, x5)', 'reversestep', async () => {
    await reset(C, 40, 0);
    for (let i = 0; i < 5; i++) {
      await cmd('fill 38 -60 -1 42 -59 6 stone'); await cmd('tp Cheater 40.5 -58 0.5 0 0'); await sleep(3600);
      await cmd('fill 38 -60 3 42 -59 6 air');
      let snapped = false;
      C.setControlState('forward', true);
      await onTick(C, 40, () => { if (!snapped && C.entity.position.z > 3.05) { C.entity.position.y -= 2; snapped = true; } });
      C.clearControlStates();
    }
    await cmd('fill 38 -60 -1 42 -59 6 air');
  });
  await scenario('CHEAT', C, 'Spam (10 messages in 3s)', 'spam', async () => {
    for (let r = 0; r < 3; r++) { for (let i = 0; i < 10; i++) { C.chat('buy my stuff ' + i); await sleep(250); } await sleep(1000); }
  });
  await scenario('CHEAT', C, 'Timer (extra move packets)', 'timer', async () => {
    await reset(C, 40, 0);
    const p = C.entity.position;
    for (let i = 0; i < 160; i++) {
      try { C._client.write('position', { x: p.x, y: p.y, z: p.z + i * 0.01, onGround: true, flags: { onGround: true, hasHorizontalCollision: false } }); } catch (e) { if (i === 0) console.log('pos write', e.message); }
      await sleep(15);
    }
  });
  await scenario('CHEAT', C, 'AutoClicker (30 CPS at air)', 'autoclicker', async () => {
    await reset(C, 40, 0); await C.look(0, -1.5, true);
    for (let i = 0; i < 120; i++) { C.swingArm(); await sleep(33); }
  });
  await scenario('CHEAT', C, 'Step (1.5 blocks in one tick, x5)', 'step', async () => {
    await reset(C, 40, 0);
    for (let i = 0; i < 6; i++) {
      await onTick(C, 2, t => { if (t === 0) { C.entity.position.y += 1.5; } });
      await sleep(400); await cmd(`tp Cheater 40.5 -60 0.5`); await sleep(3500);
    }
  });

  // ------------------------------------------------------------------ report
  legit.quit(); cheat.quit();
  await sleep(1500);
  await rcon.end();
  console.log('\n\n================ RESULTS ================');
  for (const r of results) console.log(`${r.pass ? 'PASS' : 'FAIL'}  [${r.kind}] ${r.name}${r.expect ? ' -> ' + r.expect : ''} (${r.flags} flags)${r.err ? ' ERR ' + r.err : ''}`);
  fs.writeFileSync(path.join(__dirname, 'results.json'), JSON.stringify(results, null, 2));
  const failed = results.filter(r => !r.pass).length;
  console.log(`\n${results.length - failed}/${results.length} passed`);
  process.exit(failed ? 1 : 0);
}

main().catch(e => { console.error(e); process.exit(2); });
