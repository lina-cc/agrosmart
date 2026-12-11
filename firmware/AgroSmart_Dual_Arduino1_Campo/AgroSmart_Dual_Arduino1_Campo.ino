/*
 * ============================================================================
 * AgroSmart IoT - Arquitectura Dual (Arduino #1: Estación de Campo - U3)
 * ============================================================================
 * Evolución del Sketch 1 de Ev1 para Unidad 3 (TI3V42):
 * - Adquiere TMP36 (A0), Humedad (A1) y LDR (A2).
 * - Transmite tramas protegidas con CRC-8 (polinomio 0x07) hacia Arduino #2 / App.
 * - Soporta comandos de perfil energético (<CMD:POWER:NORMAL/ECO/LOW,...*CK:XX>)
 *   y sincronización de buffer circular SRAM (32 muestras) ante desconexión.
 * ============================================================================
 */

#include <avr/sleep.h>

const int PIN_TMP36 = A0;
const int PIN_HUM   = A1;
const int PIN_LDR   = A2;
const char AUTH_TOKEN[] = "AGRO26";

const uint8_t RING_SIZE = 32;
struct FieldSample {
  int16_t tempC;
  uint8_t humedad;
  uint16_t luz;
  uint16_t seq;
};

FieldSample ringBuf[RING_SIZE];
uint8_t ringHead = 0;
uint8_t ringCount = 0;

unsigned long intervaloMs = 1500UL;
unsigned long ultimoEnvioMs = 0UL;
unsigned long ultimoPingMs = 0UL;
bool enlaceActivo = false;
uint16_t seqTx = 0;

char rxBuf[88];
uint8_t rxIdx = 0;
bool inFrame = false;

uint8_t crc8_calc(const char* data) {
  uint8_t crc = 0x00;
  while (*data) {
    crc ^= (uint8_t)(*data++);
    for (uint8_t bit = 0; bit < 8; bit++) {
      crc = (crc & 0x80) ? (uint8_t)((crc << 1) ^ 0x07) : (uint8_t)(crc << 1);
    }
  }
  return crc;
}

int8_t hexNibble(char c) {
  if (c >= '0' && c <= '9') return (int8_t)(c - '0');
  if (c >= 'A' && c <= 'F') return (int8_t)(c - 'A' + 10);
  if (c >= 'a' && c <= 'f') return (int8_t)(c - 'a' + 10);
  return -1;
}

bool parseHexByte(const char* h, uint8_t& out) {
  int8_t hi = hexNibble(h[0]);
  int8_t lo = hexNibble(h[1]);
  if (hi < 0 || lo < 0) return false;
  out = (uint8_t)((hi << 4) | lo);
  return true;
}

bool isTokenExactMatch(const char* fieldsStr) {
  const char* tokPtr = strstr(fieldsStr, "TOK:");
  if (tokPtr == NULL) return false;
  const char* val = tokPtr + 4;
  size_t len = strlen(AUTH_TOKEN);
  return (strncmp(val, AUTH_TOKEN, len) == 0) && (val[len] == '\0' || val[len] == ',');
}

void sendFramed(const char* payload) {
  char out[112];
  snprintf(out, sizeof(out), "<%s*CK:%02X>", payload, crc8_calc(payload));
  Serial.println(out);
}

void pushSample(int t, int h, int l, uint16_t seq) {
  uint8_t idx = (ringHead + ringCount) % RING_SIZE;
  if (ringCount == RING_SIZE) ringHead = (ringHead + 1) % RING_SIZE;
  else ringCount++;
  ringBuf[idx] = {(int16_t)t, (uint8_t)h, (uint16_t)l, seq};
}

void flushRing() {
  char p[90];
  while (ringCount > 0) {
    FieldSample s = ringBuf[ringHead];
    ringHead = (ringHead + 1) % RING_SIZE;
    ringCount--;
    bool servo = (s.tempC > 28 || s.humedad > 75);
    bool led = (s.luz < 300);
    bool buz = (s.tempC < 10 || s.tempC > 38);
    snprintf(p, sizeof(p), "BUF:T:%d,H:%u,L:%u,M:A,S:%d,U:%d,B:%d,SEQ:%u",
             s.tempC, s.humedad, s.luz, servo ? 1 : 0, led ? 1 : 0, buz ? 1 : 0, s.seq);
    sendFramed(p);
    delay(40);
  }
}

void handleCmd(char* inner) {
  char* ck = strstr(inner, "*CK:");
  if (!ck || strlen(ck) < 6) return;
  *ck = '\0';
  uint8_t rxCrc = 0;
  if (!parseHexByte(ck + 4, rxCrc) || rxCrc != crc8_calc(inner)) return;
  if (strncmp(inner, "CMD:", 4) != 0) return;
  if (!isTokenExactMatch(inner + 4)) return;

  enlaceActivo = true;
  ultimoPingMs = millis();

  if (strstr(inner, "POWER:NORMAL")) intervaloMs = 1500UL;
  else if (strstr(inner, "POWER:ECO")) intervaloMs = 5000UL;
  else if (strstr(inner, "POWER:LOW")) intervaloMs = 10000UL;
  else if (strstr(inner, "SYNC_BUF:ALL")) flushRing();
}

void setup() {
  Serial.begin(9600);
  ultimoPingMs = millis();
}

void loop() {
  while (Serial.available() > 0) {
    char c = (char)Serial.read();
    if (c == '<') { inFrame = true; rxIdx = 0; }
    else if (c == '>' && inFrame) { rxBuf[rxIdx] = '\0'; inFrame = false; handleCmd(rxBuf); }
    else if (inFrame) {
      if (rxIdx < sizeof(rxBuf) - 1) rxBuf[rxIdx++] = c;
      else { inFrame = false; rxIdx = 0; }
    }
  }

  unsigned long now = millis();
  if (enlaceActivo && (now - ultimoPingMs > 10000UL)) {
    enlaceActivo = false;
  }

  if (now - ultimoEnvioMs >= intervaloMs) {
    ultimoEnvioMs = now;
    float v = analogRead(PIN_TMP36) * (5.0f / 1024.0f);
    int tempC = constrain((int)((v - 0.5f) * 100.0f), -40, 85);
    int hum = constrain(map(analogRead(PIN_HUM), 0, 1023, 0, 100), 0, 100);
    int luz = constrain(analogRead(PIN_LDR), 0, 1023);
    seqTx = (seqTx + 1) % 10000;

    bool servo = (tempC > 28 || hum > 75);
    bool led = (luz < 300);
    bool buz = (tempC < 10 || tempC > 38);

    char payload[90];
    snprintf(payload, sizeof(payload), "T:%d,H:%d,L:%d,M:A,S:%d,U:%d,B:%d,SEQ:%u",
             tempC, hum, luz, servo ? 1 : 0, led ? 1 : 0, buz ? 1 : 0, seqTx);
    sendFramed(payload);

    if (!enlaceActivo) {
      pushSample(tempC, hum, luz, seqTx);
    }
  }

  set_sleep_mode(SLEEP_MODE_IDLE);
  sleep_enable();
  sleep_mode();
  sleep_disable();
}
