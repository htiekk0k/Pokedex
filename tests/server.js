// Serves the app's web files plus a fake /net endpoint that answers from tests/fixtures,
// so the UI can be tested without the phone or the internet.
const http = require('http');
const fs = require('fs');
const path = require('path');

const WWW = path.join(__dirname, '..', 'app', 'src', 'main', 'assets', 'www');
const FX = path.join(__dirname, 'fixtures');

const ROUTES = [
  [/\/data\/pokedex\.json$/, 'pokedex.json'],
  [/\/data\/moves\.json$/, 'moves.json'],
  [/pokemon-species\/6\/?$/, 'species-6.json'],
  [/\/pokemon\/6\/?$/, 'pokemon-6.json'],
  [/evolution-chain\/2\/?$/, 'chain-2.json'],
  [/pokemon\?limit/, 'plist.json'],
  [/sets\/index\.json$/, 'index.json'],
  [/sets\/gen9\.json$/, 'sets-gen9.json'],
  [/sets\/champions\.json$/, 'champions.json'],
  [/randbats\/gen9randombattle/, 'rb.json'],
  [/ability\/blaze/, 'ability-blaze.json'],
  [/move\/ember/, 'move-ember.json'],
  [/move\/will-o-wisp/, 'move-will-o-wisp.json'],
  [/\.png$/, 'sprite.png'],
];
const TYPES = {'.html': 'text/html', '.js': 'application/javascript', '.css': 'text/css', '.json': 'application/json', '.png': 'image/png'};

function start(port = 0) {
  const server = http.createServer((req, res) => {
    const url = new URL(req.url, 'http://localhost');
    if (url.pathname === '/net') {
      const target = url.searchParams.get('u') || '';
      const hit = ROUTES.find(([re]) => re.test(target));
      if (!hit) { res.writeHead(504); return res.end('offline'); }
      res.writeHead(200, {'Content-Type': TYPES[path.extname(hit[1])]});
      return res.end(fs.readFileSync(path.join(FX, hit[1])));
    }
    const rel = url.pathname === '/' ? 'index.html' : url.pathname.slice(1);
    const file = path.join(WWW, rel);
    if (!file.startsWith(WWW) || !fs.existsSync(file)) { res.writeHead(404); return res.end(); }
    res.writeHead(200, {'Content-Type': TYPES[path.extname(file)] || 'application/octet-stream'});
    res.end(fs.readFileSync(file));
  });
  return new Promise(resolve => server.listen(port, '127.0.0.1', () => resolve(server)));
}

module.exports = {start};
if (require.main === module) start(8099).then(() => console.log('http://127.0.0.1:8099/index.html'));
