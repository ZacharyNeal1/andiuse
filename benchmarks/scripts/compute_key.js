const crypto = require('crypto');
const spki = 'MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEsB_d4iZ8_KLi4PP0ve4LZuq_HXiPD4yq5M8l2BhDSQINiQmYUykiUovg0hA2mOtUVYhOFAIxTWIutLcBACm2Lw';
const buf = Buffer.from(spki, 'base64url');
const hash = crypto.createHash('sha256').update(buf).digest('base64url');
console.log('keyId:', hash);
