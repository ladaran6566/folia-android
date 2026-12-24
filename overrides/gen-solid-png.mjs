// 生成纯色 PNG（不依赖 ImageMagick/sharp），供 CI 做启动图源图使用。
// 用法：node gen-solid-png.mjs <输出路径> <宽> <高> <#rrggbb>
import { deflateSync } from 'node:zlib';
import { writeFileSync } from 'node:fs';

const [out, wArg, hArg, hex = '#09090b'] = process.argv.slice(2);
const width = Number(wArg) || 2732;
const height = Number(hArg) || 2732;
const m = /^#?([0-9a-f]{6})$/i.exec(hex);
if (!m) throw new Error('颜色格式应为 #rrggbb：' + hex);
const r = parseInt(m[1].slice(0, 2), 16);
const g = parseInt(m[1].slice(2, 4), 16);
const b = parseInt(m[1].slice(4, 6), 16);

const crcTable = new Uint32Array(256);
for (let n = 0; n < 256; n++) {
  let c = n;
  for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
  crcTable[n] = c >>> 0;
}
const crc32 = (buf) => {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i++) c = crcTable[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
};
const chunk = (type, data) => {
  const len = Buffer.alloc(4);
  len.writeUInt32BE(data.length);
  const body = Buffer.concat([Buffer.from(type, 'ascii'), data]);
  const crc = Buffer.alloc(4);
  crc.writeUInt32BE(crc32(body));
  return Buffer.concat([len, body, crc]);
};

const ihdr = Buffer.alloc(13);
ihdr.writeUInt32BE(width, 0);
ihdr.writeUInt32BE(height, 4);
ihdr[8] = 8; // bit depth
ihdr[9] = 2; // RGB
ihdr[10] = 0;
ihdr[11] = 0;
ihdr[12] = 0;

// 每行：1 字节滤波类型 0 + width 个 RGB 像素
const row = Buffer.alloc(1 + width * 3);
for (let x = 0; x < width; x++) {
  row[1 + x * 3] = r;
  row[2 + x * 3] = g;
  row[3 + x * 3] = b;
}
const stride = row.length;
const raw = Buffer.alloc(stride * height);
for (let y = 0; y < height; y++) row.copy(raw, y * stride);

const png = Buffer.concat([
  Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
  chunk('IHDR', ihdr),
  chunk('IDAT', deflateSync(raw, { level: 9 })),
  chunk('IEND', Buffer.alloc(0)),
]);
writeFileSync(out, png);
console.log(`已生成 ${out}（${width}x${height} ${hex}，${png.length} 字节）`);
