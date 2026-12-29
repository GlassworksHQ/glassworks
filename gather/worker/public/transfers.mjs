// Shared by the browser and the paired stdio client. Keep every request below
// the ingress limit, including binary backups returned from the owner.
export const chunkSize = 16 * 1024 * 1024;
export const binaryLimit = 512 * 1024 * 1024;
export const fileLimit = 128;

async function request(url, options) {
  for (let attempt = 0; ; attempt++) {
    // nosemgrep: rules_lgpl_javascript_ssrf_rule-node-ssrf -- the URL is the Gather origin the caller is paired with and redirects are refused
    const response = await fetch(url, { ...options, redirect: 'error' });
    if (response.status !== 429 || attempt >= 6) return response;
    await new Promise((resolve) => setTimeout(resolve, 10000));
  }
}

export async function upload(origin, key, path, bytes, sha, name = '', progress, delegate) {
  const size = bytes.size ?? bytes.byteLength;
  if (!size || size > binaryLimit) throw Error('Invalid file size');
  let upload = '';
  for (let offset = 0; offset < size; offset += chunkSize) {
    const end = Math.min(size, offset + chunkSize);
    const res = await request(origin + '/transfer/' + path, {
      method: 'PUT',
      headers: {
        ...(delegate ? { 'X-Gather-Agent': delegate } : { Origin: origin }),
        Authorization: 'Bearer ' + key,
        'X-SHA256': sha,
        'X-Size': String(size),
        'X-Offset': String(offset),
        'X-Upload': upload,
        'X-Name': encodeURIComponent(name),
      },
      body: bytes.subarray ? bytes.subarray(offset, end) : bytes.slice(offset, end),
    });
    if (!res.ok) throw Error('Transfer refused');
    progress?.(end / size);
    if (end === size) {
      const result = await res.clone().json();
      if (result.sha256 !== sha || result.size !== size) throw Error('Transfer verification failed');
      return res;
    }
    const next = await res.json();
    if (!next.upload || next.offset !== end) throw Error('Unexpected upload offset');
    upload = next.upload;
  }
}

export async function download(origin, key, file, delegate) {
  const bytes = new Uint8Array(file.size);
  let sha;
  for (let offset = 0; offset < file.size; offset += chunkSize) {
    const end = Math.min(file.size, offset + chunkSize);
    const res = await request(origin + '/artifacts/' + file.id, {
      headers: { Authorization: 'Bearer ' + key, Range: 'bytes=' + offset + '-' + (end - 1), ...(delegate ? { 'X-Gather-Agent': delegate } : {}) },
    });
    if (
      res.status !== 206 ||
      res.headers.get('Content-Range') !== 'bytes ' + offset + '-' + (end - 1) + '/' + file.size
    )
      throw Error('Unexpected download range');
    sha ??= res.headers.get('X-SHA256');
    const part = new Uint8Array(await res.arrayBuffer());
    if (part.length !== end - offset || !sha || sha !== res.headers.get('X-SHA256')) throw Error('Incomplete download');
    bytes.set(part, offset);
  }
  return new Response(
    new ReadableStream({
      start(controller) {
        controller.enqueue(bytes);
        controller.close();
      },
    }),
    { headers: { 'X-SHA256': sha } },
  );
}
