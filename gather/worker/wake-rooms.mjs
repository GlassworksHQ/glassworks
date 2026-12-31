// After a deploy, wake every room once so it takes up the new version now, not when somebody opens
// it. Asking for a seat is no activity. Uses this computer's gather_access grant and prints no keys.
import { team } from '../maintainer.mjs';

const local = process.argv.includes('--local');
const origin = local ? 'http://127.0.0.1:' + (process.env.GATHER_PORT || 8792) : 'https://gather.glassworks.dev';
try {
  const { rooms } = await team(origin, '/workspace');
  let awake = 0;
  for (const { key } of rooms) {
    try {
      await team(origin, '/seat', undefined, key);
      awake++;
    } catch {
      console.error('Room ' + key.slice(0, 24) + ' did not answer.');
    }
  }
  console.log('Woke ' + awake + ' of ' + rooms.length + ' rooms.');
  if (awake < rooms.length) process.exitCode = 1;
} catch (error) {
  console.error(error.message);
  process.exitCode = 1;
}
