/*
 * ============================================================================
 * AgroSmart IoT - Arquitectura Dual (Arduino #2: Estación de Control - U3)
 * ============================================================================
 * Evolución del Sketch 2 de Ev1 para Unidad 3 (TI3V42):
 * - Recibe telemetría con CRC-8 desde Arduino #1 (USB Serial) o comandos
 *   bidireccionales desde la App Android vía HC-05 (SoftwareSerial D10/D11).
 * - Verifica integridad CRC-8 y token TOK:AGRO26 antes de accionar actuadores.
 * - Controla Servo SG90 (D9), LED UV (D13) y Buzzer (D8) en modo AUTO o MANUAL.
 * - Responde <ACK:...*CK:XX> y reenvía telemetría validada hacia Android.
 * - Mantiene Failsafe automático ante timeout de 5000 ms sin señal de campo.
 * ============================================================================
 */

#include <Servo.h>
#include <SoftwareSerial.h>
#include <avr/sleep.h>

const int PIN_BUZZER = 8;
const int PIN_SERVO  = 9;
const int PIN_BT_RX  = 10;
const int PIN_BT_TX  = 11;
const int PIN_LED    = 13;

const char AUTH_TOKEN[] = "AGRO26";
const unsigned long TIMEOUT_FALLO_MS = 5000UL;

Servo servoTragaluz;
SoftwareSerial btSerial(PIN_BT_RX, PIN_BT_TX);

bool modoManual = false;
bool manualServo = false;
bool manualLed = false;
bool buzzerSilenciado = false;
bool buzzerTest = false;

int ultimoTemp = 22;
int ultimoHum = 60;
int ultimoLuz = 600;
unsigned long tiempoUltimaTrama = 0UL;

char rxSerial[96];
uint8_t idxSerial = 0;
bool inSerial = false;

char rxBt[96];
uint8_t idxBt = 0;
bool inBt = false;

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

void sendBtFramed(const char* payload) {
  char out[112];
  snprintf(out, sizeof(out), "<%s*CK:%02X>", payload, crc8_calc(payload));
  btSerial.println(out);
}

void applyActuators() {
  bool servoOpen = modoManual ? manualServo : (ultimoTemp > 28 || ultimoHum > 75);
  bool ledOn = modoManual ? manualLed : (ultimoLuz < 300);
  bool buzOn = buzzerTest || (!buzzerSilenciado && (ultimoTemp < 10 || ultimoTemp > 38));

  servoTragaluz.write(servoOpen ? 90 : 0);
  digitalWrite(PIN_LED, ledOn ? HIGH : LOW);
  if (buzOn) tone(PIN_BUZZER, 1000, 200);
  else noTone(PIN_BUZZER);
}

void processIncomingFrame(char* inner, bool fromBluetooth) {
  bool crcVerified = false;
  char* ck = strstr(inner, "*CK:");
  if (ck != NULL) {
    if (strlen(ck) < 6) {
      if (fromBluetooth) sendBtFramed("ACK:CRC,ERR_CRC_FMT,SEQ:0");
      return;
    }
    *ck = '\0';
    uint8_t rxCrc = 0;
    if (!parseHexByte(ck + 4, rxCrc) || rxCrc != crc8_calc(inner)) {
      if (fromBluetooth) sendBtFramed("ACK:CRC,ERR_CRC,SEQ:0");
      return;
    }
    crcVerified = true;
  }

  // Caso 1: Comando desde la App Android (exige CRC-8 válido obligatorio bajo ISO 27400)
  if (strncmp(inner, "CMD:", 4) == 0) {
    if (!crcVerified) {
      if (fromBluetooth) sendBtFramed("ACK:PARSE,ERR_NO_CRC,SEQ:0");
      return;
    }
    char* cmdStart = inner + 4;
    char* comma = strchr(cmdStart, ',');
    if (!comma) return;
    *comma = '\0';
    int seq = 0;
    char* seqPtr = strstr(comma + 1, "SEQ:");
    if (seqPtr) seq = atoi(seqPtr + 4);
    if (!isTokenExactMatch(comma + 1)) {
      char ack[64];
      snprintf(ack, sizeof(ack), "ACK:%s,ERR_AUTH,SEQ:%d", cmdStart, seq);
      sendBtFramed(ack);
      return;
    }

    if (strcmp(cmdStart, "MODE:AUTO") == 0) { modoManual = false; buzzerSilenciado = false; buzzerTest = false; }
    else if (strcmp(cmdStart, "MODE:MANUAL") == 0) { modoManual = true; }
    else if (strcmp(cmdStart, "SERVO:OPEN") == 0) { modoManual = true; manualServo = true; }
    else if (strcmp(cmdStart, "SERVO:CLOSE") == 0) { modoManual = true; manualServo = false; }
    else if (strcmp(cmdStart, "LED:ON") == 0) { modoManual = true; manualLed = true; }
    else if (strcmp(cmdStart, "LED:OFF") == 0) { modoManual = true; manualLed = false; }
    else if (strcmp(cmdStart, "BUZZER:MUTE") == 0) { buzzerSilenciado = true; buzzerTest = false; }
    else if (strcmp(cmdStart, "BUZZER:TEST") == 0) { buzzerSilenciado = false; buzzerTest = true; }
    else if (strcmp(cmdStart, "FAILSAFE:RESET") == 0) { modoManual = false; buzzerSilenciado = false; buzzerTest = false; }
    else if (strncmp(cmdStart, "POWER:", 6) == 0 || strcmp(cmdStart, "SYNC_BUF:ALL") == 0 || strcmp(cmdStart, "PING:STATUS") == 0) {
      // Reenvía el comando autenticado hacia Arduino #1 por Serial
      char fwd[96];
      snprintf(fwd, sizeof(fwd), "CMD:%s,SEQ:%d,TOK:%s", cmdStart, seq, AUTH_TOKEN);
      char out[112];
      snprintf(out, sizeof(out), "<%s*CK:%02X>", fwd, crc8_calc(fwd));
      Serial.println(out);
    } else {
      char ack[64];
      snprintf(ack, sizeof(ack), "ACK:%s,ERR_UNKNOWN,SEQ:%d", cmdStart, seq);
      sendBtFramed(ack);
      return;
    }

    applyActuators();
    char ack[64];
    snprintf(ack, sizeof(ack), "ACK:%s,OK,SEQ:%d", cmdStart, seq);
    sendBtFramed(ack);
    return;
  }

  // Caso 2: Telemetría desde Arduino #1
  char* tPtr = strstr(inner, "T:");
  char* hPtr = strstr(inner, "H:");
  char* lPtr = strstr(inner, "L:");
  if (tPtr && hPtr && lPtr) {
    ultimoTemp = constrain(atoi(tPtr + 2), -40, 85);
    ultimoHum  = constrain(atoi(hPtr + 2), 0, 100);
    ultimoLuz  = constrain(atoi(lPtr + 2), 0, 1023);
    tiempoUltimaTrama = millis();
    applyActuators();
    // Reenvía trama verificada hacia la App Android vía Bluetooth
    sendBtFramed(inner);
  }
}

void feedChar(char c, char* buf, uint8_t& idx, bool& inF, uint8_t maxLen, bool fromBt) {
  if (c == '<') { inF = true; idx = 0; }
  else if (c == '>' && inF) { buf[idx] = '\0'; inF = false; processIncomingFrame(buf, fromBt); }
  else if (inF) {
    if (idx < maxLen - 1) buf[idx++] = c;
    else { inF = false; idx = 0; }
  }
}

void setup() {
  Serial.begin(9600);
  btSerial.begin(9600);
  pinMode(PIN_LED, OUTPUT);
  pinMode(PIN_BUZZER, OUTPUT);
  servoTragaluz.attach(PIN_SERVO);
  servoTragaluz.write(0);
  digitalWrite(PIN_LED, LOW);
  tiempoUltimaTrama = millis();
}

void loop() {
  while (Serial.available() > 0) {
    feedChar((char)Serial.read(), rxSerial, idxSerial, inSerial, sizeof(rxSerial), false);
  }
  while (btSerial.available() > 0) {
    feedChar((char)btSerial.read(), rxBt, idxBt, inBt, sizeof(rxBt), true);
  }

  // Failsafe preventivo ante timeout > 5 segundos sin telemetría de campo
  if (!modoManual && (millis() - tiempoUltimaTrama > TIMEOUT_FALLO_MS)) {
    servoTragaluz.write(0);
    digitalWrite(PIN_LED, LOW);
    noTone(PIN_BUZZER);
  }

  set_sleep_mode(SLEEP_MODE_IDLE);
  sleep_enable();
  sleep_mode();
  sleep_disable();
}
