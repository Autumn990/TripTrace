/* 零依赖标准 QR Code 编码器（ISO/IEC 18004, Byte 模式, ECC-L, Version 1–10，支持 UTF-8 短链）。 */
"use strict";

(function () {
  window.App = window.App || {};

  // Version 1..10, ECC Level L: [totalCodewords, ecCodewordsPerBlock, group1Blocks, group1DataCw, group2Blocks, group2DataCw]
  const VERSIONS = [
    null,
    [26, 7, 1, 19, 0, 0],
    [44, 10, 1, 34, 0, 0],
    [70, 15, 1, 55, 0, 0],
    [100, 20, 1, 80, 0, 0],
    [134, 26, 1, 108, 0, 0],
    [172, 18, 2, 68, 0, 0],
    [196, 20, 2, 78, 0, 0],
    [242, 24, 2, 97, 0, 0],
    [292, 30, 2, 116, 0, 0],
    [346, 18, 2, 68, 2, 69],
  ];

  // Alignment pattern centers for Version 1..10
  const ALIGN = [
    null, [], [6, 18], [6, 22], [6, 26], [6, 30], [6, 34],
    [6, 22, 38], [6, 24, 42], [6, 26, 46], [6, 28, 50],
  ];

  // GF(256) with primitive polynomial 0x11D
  const GF_EXP = new Uint8Array(512);
  const GF_LOG = new Uint8Array(256);
  (function initGalois() {
    let x = 1;
    for (let i = 0; i < 255; i++) {
      GF_EXP[i] = x;
      GF_LOG[x] = i;
      x <<= 1;
      if (x & 0x100) x ^= 0x11D;
    }
    for (let i = 255; i < 512; i++) GF_EXP[i] = GF_EXP[i - 255];
  })();

  function gfMul(a, b) {
    return (a === 0 || b === 0) ? 0 : GF_EXP[GF_LOG[a] + GF_LOG[b]];
  }

  function polyMul(p, q) {
    const out = new Uint8Array(p.length + q.length - 1);
    for (let i = 0; i < p.length; i++) {
      for (let j = 0; j < q.length; j++) out[i + j] ^= gfMul(p[i], q[j]);
    }
    return out;
  }

  function rsGenerator(degree) {
    let g = new Uint8Array([1]);
    for (let i = 0; i < degree; i++) g = polyMul(g, new Uint8Array([1, GF_EXP[i]]));
    return g;
  }

  function rsRemainder(data, ecLen) {
    const gen = rsGenerator(ecLen);
    const res = new Uint8Array(data.length + ecLen);
    res.set(data, 0);
    for (let i = 0; i < data.length; i++) {
      const coef = res[i];
      if (coef === 0) continue;
      for (let j = 0; j < gen.length; j++) res[i + j] ^= gfMul(gen[j], coef);
    }
    return res.slice(data.length);
  }

  function pickVersion(byteLen) {
    for (let v = 1; v < VERSIONS.length; v++) {
      const [, , g1b, g1d, g2b, g2d] = VERSIONS[v];
      const dataCap = g1b * g1d + g2b * g2d;
      const lenBits = v <= 9 ? 8 : 16;
      const overheadBits = 4 + lenBits;
      if (overheadBits + byteLen * 8 <= dataCap * 8) return v;
    }
    throw new Error("二维码内容过长（超过 Version 10-L 容量）");
  }

  function encodeData(bytes, version) {
    const [, ecPerBlock, g1b, g1d, g2b, g2d] = VERSIONS[version];
    const totalDataCw = g1b * g1d + g2b * g2d;
    const bits = [];
    const pushBits = (val, n) => {
      for (let i = n - 1; i >= 0; i--) bits.push((val >>> i) & 1);
    };

    // Byte mode indicator 0100
    pushBits(0b0100, 4);
    pushBits(bytes.length, version <= 9 ? 8 : 16);
    for (let i = 0; i < bytes.length; i++) pushBits(bytes[i], 8);

    // Terminator up to 4 bits
    const rem = totalDataCw * 8 - bits.length;
    pushBits(0, Math.min(4, Math.max(0, rem)));
    while (bits.length % 8 !== 0) bits.push(0);

    const dataCw = [];
    for (let i = 0; i < bits.length; i += 8) {
      let b = 0;
      for (let j = 0; j < 8; j++) b = (b << 1) | bits[i + j];
      dataCw.push(b);
    }
    const pads = [0xEC, 0x11];
    let pIdx = 0;
    while (dataCw.length < totalDataCw) dataCw.push(pads[(pIdx++) & 1]);

    // Split into blocks and compute RS ECC
    const dataBlocks = [];
    const ecBlocks = [];
    let offset = 0;
    for (let i = 0; i < g1b; i++) {
      const blk = new Uint8Array(dataCw.slice(offset, offset + g1d));
      offset += g1d;
      dataBlocks.push(blk);
      ecBlocks.push(rsRemainder(blk, ecPerBlock));
    }
    for (let i = 0; i < g2b; i++) {
      const blk = new Uint8Array(dataCw.slice(offset, offset + g2d));
      offset += g2d;
      dataBlocks.push(blk);
      ecBlocks.push(rsRemainder(blk, ecPerBlock));
    }

    // Interleave data codewords, then EC codewords
    const out = [];
    const maxDataLen = Math.max(g1d, g2d || 0);
    for (let i = 0; i < maxDataLen; i++) {
      for (const b of dataBlocks) if (i < b.length) out.push(b[i]);
    }
    for (let i = 0; i < ecPerBlock; i++) {
      for (const e of ecBlocks) if (i < e.length) out.push(e[i]);
    }
    return out;
  }

  function makeMatrix(size) {
    return Array.from({ length: size }, () => new Uint8Array(size));
  }

  function setFunction(mat, isFunc, x, y, val) {
    mat[y][x] = val ? 1 : 0;
    isFunc[y][x] = 1;
  }

  function drawFinder(mat, isFunc, size, ox, oy) {
    for (let dy = -1; dy <= 7; dy++) {
      for (let dx = -1; dx <= 7; dx++) {
        const x = ox + dx, y = oy + dy;
        if (x < 0 || y < 0 || x >= size || y >= size) continue;
        const inBox = dx >= 0 && dx <= 6 && dy >= 0 && dy <= 6;
        const dark = inBox && (
          dx === 0 || dx === 6 || dy === 0 || dy === 6 ||
          (dx >= 2 && dx <= 4 && dy >= 2 && dy <= 4)
        );
        setFunction(mat, isFunc, x, y, dark);
      }
    }
  }

  function drawAlignment(mat, isFunc, cx, cy) {
    for (let dy = -2; dy <= 2; dy++) {
      for (let dx = -2; dx <= 2; dx++) {
        const d = Math.max(Math.abs(dx), Math.abs(dy));
        setFunction(mat, isFunc, cx + dx, cy + dy, d === 0 || d === 2);
      }
    }
  }

  function bchFormat(ecBits, mask) {
    const data = (ecBits << 3) | mask;
    let rem = data << 10;
    for (let i = 14; i >= 10; i--) {
      if ((rem >>> i) & 1) rem ^= (0x537 << (i - 10));
    }
    return ((data << 10) | rem) ^ 0x5412;
  }

  function bchVersion(version) {
    let rem = version << 12;
    for (let i = 17; i >= 12; i--) {
      if ((rem >>> i) & 1) rem ^= (0x1F25 << (i - 12));
    }
    return (version << 12) | rem;
  }

  function drawFormatBits(mat, isFunc, size, mask) {
    // ECC Level L format indicator = 01
    const bits = bchFormat(0b01, mask);
    for (let i = 0; i <= 5; i++) setFunction(mat, isFunc, 8, i, (bits >>> i) & 1);
    setFunction(mat, isFunc, 8, 7, (bits >>> 6) & 1);
    setFunction(mat, isFunc, 8, 8, (bits >>> 7) & 1);
    setFunction(mat, isFunc, 7, 8, (bits >>> 8) & 1);
    for (let i = 9; i < 15; i++) setFunction(mat, isFunc, 14 - i, 8, (bits >>> i) & 1);

    for (let i = 0; i < 8; i++) setFunction(mat, isFunc, size - 1 - i, 8, (bits >>> i) & 1);
    for (let i = 8; i < 15; i++) setFunction(mat, isFunc, 8, size - 15 + i, (bits >>> i) & 1);
    setFunction(mat, isFunc, 8, size - 8, 1); // dark module
  }

  function drawVersionBits(mat, isFunc, size, version) {
    if (version < 7) return;
    const bits = bchVersion(version);
    for (let i = 0; i < 18; i++) {
      const bit = (bits >>> i) & 1;
      const a = size - 11 + (i % 3);
      const b = Math.floor(i / 3);
      setFunction(mat, isFunc, a, b, bit);
      setFunction(mat, isFunc, b, a, bit);
    }
  }

  function placeCodewords(mat, isFunc, size, codewords) {
    let bitIdx = 0;
    const totalBits = codewords.length * 8;
    let upward = true;
    for (let col = size - 1; col >= 1; col -= 2) {
      if (col === 6) col = 5;
      for (let i = 0; i < size; i++) {
        const y = upward ? size - 1 - i : i;
        for (let dx = 0; dx < 2; dx++) {
          const x = col - dx;
          if (!isFunc[y][x]) {
            const bit = bitIdx < totalBits
              ? ((codewords[bitIdx >>> 3] >>> (7 - (bitIdx & 7))) & 1)
              : 0;
            mat[y][x] = bit;
            bitIdx++;
          }
        }
      }
      upward = !upward;
    }
  }

  function maskBit(mask, x, y) {
    switch (mask) {
      case 0: return (x + y) % 2 === 0;
      case 1: return y % 2 === 0;
      case 2: return x % 3 === 0;
      case 3: return (x + y) % 3 === 0;
      case 4: return (Math.floor(y / 2) + Math.floor(x / 3)) % 2 === 0;
      case 5: return ((x * y) % 2) + ((x * y) % 3) === 0;
      case 6: return (((x * y) % 2) + ((x * y) % 3)) % 2 === 0;
      case 7: return (((x + y) % 2) + ((x * y) % 3)) % 2 === 0;
      default: return false;
    }
  }

  function applyMask(mat, isFunc, size, mask) {
    const out = makeMatrix(size);
    for (let y = 0; y < size; y++) {
      for (let x = 0; x < size; x++) {
        out[y][x] = isFunc[y][x] ? mat[y][x] : (mat[y][x] ^ (maskBit(mask, x, y) ? 1 : 0));
      }
    }
    return out;
  }

  function penaltyScore(mat, size) {
    let score = 0;
    // N1: runs >= 5
    for (let y = 0; y < size; y++) {
      let run = 1;
      for (let x = 1; x < size; x++) {
        if (mat[y][x] === mat[y][x - 1]) run++;
        else { if (run >= 5) score += 3 + (run - 5); run = 1; }
      }
      if (run >= 5) score += 3 + (run - 5);
    }
    for (let x = 0; x < size; x++) {
      let run = 1;
      for (let y = 1; y < size; y++) {
        if (mat[y][x] === mat[y - 1][x]) run++;
        else { if (run >= 5) score += 3 + (run - 5); run = 1; }
      }
      if (run >= 5) score += 3 + (run - 5);
    }
    // N2: 2x2 blocks
    for (let y = 0; y < size - 1; y++) {
      for (let x = 0; x < size - 1; x++) {
        const v = mat[y][x];
        if (v === mat[y][x + 1] && v === mat[y + 1][x] && v === mat[y + 1][x + 1]) score += 3;
      }
    }
    // N4: dark ratio balance
    let dark = 0;
    for (let y = 0; y < size; y++) for (let x = 0; x < size; x++) dark += mat[y][x];
    const pct = Math.abs(Math.round((dark * 100) / (size * size)) - 50);
    score += Math.floor(pct / 5) * 10;
    return score;
  }

  function encode(text) {
    const str = String(text || "");
    const bytes = new TextEncoder().encode(str);
    const version = pickVersion(bytes.length);
    const size = version * 4 + 17;
    const mat = makeMatrix(size);
    const isFunc = makeMatrix(size);

    drawFinder(mat, isFunc, size, 0, 0);
    drawFinder(mat, isFunc, size, size - 7, 0);
    drawFinder(mat, isFunc, size, 0, size - 7);

    for (let i = 8; i < size - 8; i++) {
      setFunction(mat, isFunc, i, 6, i % 2 === 0);
      setFunction(mat, isFunc, 6, i, i % 2 === 0);
    }

    const pos = ALIGN[version];
    for (let i = 0; i < pos.length; i++) {
      for (let j = 0; j < pos.length; j++) {
        if ((i === 0 && j === 0) || (i === 0 && j === pos.length - 1) || (i === pos.length - 1 && j === 0)) continue;
        drawAlignment(mat, isFunc, pos[j], pos[i]);
      }
    }

    drawFormatBits(mat, isFunc, size, 0);
    drawVersionBits(mat, isFunc, size, version);

    const codewords = encodeData(bytes, version);
    placeCodewords(mat, isFunc, size, codewords);

    let bestMat = null;
    let bestScore = Infinity;
    for (let m = 0; m < 8; m++) {
      const candidate = applyMask(mat, isFunc, size, m);
      drawFormatBits(candidate, makeMatrix(size), size, m);
      const s = penaltyScore(candidate, size);
      if (s < bestScore) { bestScore = s; bestMat = candidate; }
    }
    return Array.from({ length: size }, (_, y) =>
      Array.from({ length: size }, (_, x) => bestMat[y][x] === 1)
    );
  }

  window.App.qr = { encode };
})();
