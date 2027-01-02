// Probe the actual WebView event handlers with a mock peer and synthetic audio counters.
// No network or browser. A detector edge here models an event, not a cloud VAD verdict.
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const assert = require('node:assert/strict');

const html = fs.readFileSync(path.join(__dirname, '../../app/src/main/assets/live/hub.html'), 'utf8');
const code = html.match(/<script>([\s\S]*?)<\/script>/)[1];
const edges = JSON.parse(fs.readFileSync(0, 'utf8'));
assert(edges.length > 0);

async function probe(events) {
  let energy = 0;
  const acks = [], requests = [];
  const session = {
    id: 1, ready: true, calls: new Set(), live: false,
    dc: {readyState: 'open', send: raw => requests.push(JSON.parse(raw))},
    pc: {getStats: async () => [{type: 'inbound-rtp', kind: 'audio', totalAudioEnergy: energy}]}
  };
  const ctx = vm.createContext({
    session, Walk: {story: (id, ticket, result) => acks.push(result)},
    document: {getElementById: () => ({paused: false, muted: false, volume: 1})}
  });
  vm.runInContext(code + '\nactive = session;', ctx);
  const data = {id: 1, ticket: 1, place: {title: 'Музей Карла Нильсена'}};
  await ctx.hub('arrive', JSON.stringify(data));
  assert.equal(requests.filter(e => e.type === 'response.create').length, 1);
  ctx.peerEvent(session, {type: 'output_audio_buffer.started'});
  for (const type of events) ctx.peerEvent(session, {type});
  energy = 0.02; // 1 second after the request, still far from the final chunk
  await ctx.hub('storyPulse', JSON.stringify(data));
  return {acks, interrupted: session.story?.interrupted === true};
}

(async () => {
  const clean = await probe([]);
  const noisy = await probe(edges);
  console.log('Hub at +1s:', JSON.stringify({clean, noisy}));
  if (clean.acks.includes('heard')) console.log('RISK: acknowledged before playback ended');
  if (noisy.interrupted) console.log('RISK: speech detector alone marked the pending story interrupted');
})().catch(err => {console.error(err); process.exitCode = 1});
