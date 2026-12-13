import { describe, expect, it } from 'vitest';
import { ImprovSerialClient, PacketReader, PacketType, Rpc, State, frame, parseResult, rpc, stateMessage, strings, wifiSettings, type ByteStream, type Packet } from '../src';

/** The device's side of Improv Serial, as an app behind adb implements it (state Ready = no Allow tap). */
class FakePanel implements ByteStream {
  private reader = new PacketReader();
  private cb: (c: Uint8Array) => void = () => {};
  password = 'right';
  /** When set, Wi-Fi settings are answered with only the Stopped state: no result, no error. */
  stopOnProvision = false;
  /** When set, a malformed empty State packet precedes the real answer. */
  emptyStateFirst = false;
  state: number = State.Ready;
  got: Packet[] = [];
  onData(cb: (c: Uint8Array) => void) { this.cb = cb; }
  private send(type: number, data: Uint8Array) {
    const f = frame(type, data);
    // deliver in two pieces to exercise reassembly
    queueMicrotask(() => { this.cb(f.subarray(0, 5)); this.cb(f.subarray(5)); });
  }
  private result(cmd: number, ...ss: string[]) {
    const s = strings(...ss);
    const d = new Uint8Array(2 + s.length); d[0] = cmd; d[1] = s.length; d.set(s, 2);
    this.send(PacketType.RpcResult, d);
  }
  async write(data: Uint8Array) {
    for (const p of this.reader.push(data)) {
      this.got.push(p);
      expect(p.type).toBe(PacketType.Rpc);
      const { command } = { command: p.data[0] };
      const body = p.data.subarray(2, 2 + p.data[1]!);
      if (command === Rpc.RequestState) {
        if (this.emptyStateFirst) this.send(PacketType.State, new Uint8Array(0));
        this.send(PacketType.State, Uint8Array.of(this.state));
      }
      if (command === Rpc.RequestInfo) this.result(Rpc.RequestInfo, 'Glassworks', '0.1.0', 'Allwinner A133', 'S1 Panel');
      if (command === Rpc.ScanWifi) {
        this.result(Rpc.ScanWifi, 'Home Net', '-61', 'YES');
        this.result(Rpc.ScanWifi, 'Cafe', '-70', 'NO');
        this.result(Rpc.ScanWifi, 'Home Net', '-48', 'YES');
        this.result(Rpc.ScanWifi);
      }
      if (command === Rpc.WifiSettings) {
        if (this.stopOnProvision) {
          this.send(PacketType.State, Uint8Array.of(State.Stopped));
        } else {
          if (this.emptyStateFirst) this.send(PacketType.State, new Uint8Array(0));
          const r = parseResult(Uint8Array.of(0, body.length, ...body));
          this.send(PacketType.State, Uint8Array.of(State.Provisioning));
          if (r.strings[1] === this.password) {
            this.send(PacketType.State, Uint8Array.of(State.Provisioned));
            this.result(Rpc.WifiSettings, 'http://192.168.1.50:6053');
          } else {
            this.send(PacketType.Error, Uint8Array.of(0x03));
          }
        }
      }
    }
  }
  async close() {}
}

describe('Improv Serial framing', () => {
  it('frames packets exactly as the spec: IMPROV, version 1, type, length, data, checksum', () => {
    const f = rpc(Rpc.RequestState);
    expect(Array.from(f)).toEqual([0x49, 0x4d, 0x50, 0x52, 0x4f, 0x56, 1, 0x03, 2, 0x02, 0, (0x49 + 0x4d + 0x50 + 0x52 + 0x4f + 0x56 + 1 + 3 + 2 + 2) & 0xff]);
    const w = wifiSettings('Net', 'pw');
    expect(Array.from(w.subarray(9, 9 + w[8]!))).toEqual([0x01, 7, 3, 0x4e, 0x65, 0x74, 2, 0x70, 0x77]);
  });

  it('the reader resyncs after garbage and a corrupt packet', () => {
    const good = frame(PacketType.State, Uint8Array.of(State.Ready));
    const bad = frame(PacketType.State, Uint8Array.of(State.Provisioned)); bad[bad.length - 1]! ^= 0xff;
    const r = new PacketReader();
    const got = [...r.push(Uint8Array.of(1, 2, 3)), ...r.push(bad), ...r.push(good.subarray(0, 4)), ...r.push(good.subarray(4))];
    expect(got).toEqual([{ type: PacketType.State, data: Uint8Array.of(State.Ready) }]);
  });
});

describe('ImprovSerialClient against a simulated panel', () => {
  it('state, info, scan (deduplicated, strongest first)', async () => {
    const c = new ImprovSerialClient(new FakePanel());
    expect(await c.requestState()).toBe(State.Ready);
    expect((await c.info()).name).toBe('S1 Panel');
    expect(await c.scan()).toEqual([
      { ssid: 'Home Net', rssi: -48, secure: true },
      { ssid: 'Cafe', rssi: -70, secure: false },
    ]);
  });

  it('provisions and returns the redirect URL; a wrong password is a clear error', async () => {
    const panel = new FakePanel();
    const c = new ImprovSerialClient(panel);
    const progress: string[] = [];
    expect(await c.provision('Home Net', 'right', (s) => progress.push(s))).toBe('http://192.168.1.50:6053');
    expect(progress).toEqual(['Connecting to Home Net…']);
    await expect(c.provision('Home Net', 'wrong')).rejects.toThrow(/^The device could not join/);
  });

  it('names the stopped state (0x00): the device is not ready to set up Wi-Fi', async () => {
    const panel = new FakePanel();
    panel.state = State.Stopped;
    const c = new ImprovSerialClient(panel);
    expect(State.Stopped).toBe(0x00);
    expect(await c.requestState()).toBe(State.Stopped);
    expect(c.state).toBe(State.Stopped);
    expect(stateMessage(State.Stopped, 'panel')).toBe("The panel isn't ready to set up Wi-Fi right now.");
  });

  it('stateMessage covers Ready, Provisioning, Provisioned, and unknown states', () => {
    expect(stateMessage(State.Ready, 'panel')).toBe('The panel is ready to set up Wi-Fi.');
    expect(stateMessage(State.Provisioning, 'panel')).toBe('The panel is connecting to Wi-Fi…');
    expect(stateMessage(State.Provisioned, 'panel')).toBe('The panel is on Wi-Fi.');
    expect(stateMessage(0x7f, 'panel')).toBe('state 127');
  });

  it('provisioning fails promptly when the device reports only Stopped: no result or error follows', async () => {
    const panel = new FakePanel();
    panel.stopOnProvision = true;
    const c = new ImprovSerialClient(panel, { deviceLabel: 'panel' });
    const progress: string[] = [];
    // A short timeout keeps a regression (waiting it out) from hanging the test.
    await expect(c.provision('Home Net', 'right', (s) => progress.push(s), 1000))
      .rejects.toThrow("The panel isn't ready to set up Wi-Fi right now.");
    expect(progress).toEqual([]);
    // The pending waiter was cleaned up, so a later provision still works.
    panel.stopOnProvision = false;
    expect(await c.provision('Home Net', 'right')).toBe('http://192.168.1.50:6053');
  });

  it('ignores a malformed empty State packet instead of reporting Stopped', async () => {
    const panel = new FakePanel();
    panel.emptyStateFirst = true;
    const c = new ImprovSerialClient(panel);
    const seen: number[] = [];
    c.onState = (s) => seen.push(s);
    expect(await c.requestState()).toBe(State.Ready);
    expect(c.state).toBe(State.Ready);
    expect(seen).toEqual([State.Ready]);
  });

  it('provisioning ignores a malformed empty State packet (no false Stopped)', async () => {
    const panel = new FakePanel();
    panel.emptyStateFirst = true;
    const c = new ImprovSerialClient(panel);
    const seen: number[] = [];
    c.onState = (s) => seen.push(s);
    const progress: string[] = [];
    expect(await c.provision('Home Net', 'right', (s) => progress.push(s))).toBe('http://192.168.1.50:6053');
    expect(seen).toEqual([State.Provisioning, State.Provisioned]);
    expect(progress).toEqual(['Connecting to Home Net…']);
  });

  it('names the device in errors as asked', async () => {
    const panel = new FakePanel();
    const c = new ImprovSerialClient(panel, { deviceLabel: 'panel' });
    await expect(c.provision('Home Net', 'wrong')).rejects.toThrow(/^The panel could not join/);
  });
});
