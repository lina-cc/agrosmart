/*
 * ============================================================================
 * AgroSmart IoT - Firmware Integrado Bidireccional (Unidad 2 y 3 - TI3V42)
 * ============================================================================
 * Microcontrolador: Arduino Uno R3 (ATmega328P, 16 MHz, 2 KB SRAM, 1 KB EEPROM)
 * Enlace inalámbrico: Módulo Bluetooth HC-05 / HC-06 (SPP a 9600 bps)
 *   - Pin D10 (RX Arduino) <- TX HC-05
 *   - Pin D11 (TX Arduino) -> Divisor resistivo 1k/2k -> RX HC-05 (3.3V)
 *
 * Sensores (heredados de Ev1):
 *   - A0: Sensor de temperatura TMP36
 *   - A1: Potenciómetro simulador de humedad de sustrato (0 - 100%)
 *   - A2: Fotorresistencia LDR (0 - 1023 ADC)
 *
 * Actuadores (heredados de Ev1):
 *   - D9: Servomotor SG90 (Tragaluz: 0° cerrado / 90° abierto)
 *   - D13: LED UV de fotosíntesis asistida
 *   - D8: Buzzer piezoeléctrico de alarma preventiva (1000 Hz)
 *
 * Características Unidad 3:
 *   1. Envío y recepción serial bidireccional con CRC-8 (polinomio 0x07).
 *   2. Validación de token de autorización (TOK:AGRO26) en comandos entrantes.
 *   3. Buffer circular temporal en SRAM (32 tramas = 320 bytes) + EEPROM crítica
 *      para operar sin pérdida de datos cuando la app móvil pierde enlace.
 *   4. Optimización energética: modo SLEEP_MODE_IDLE (avr/sleep.h) + perfiles
 *      dinámicos NORMAL (1.5s), ECO (5s) y LOW (10s) ordenados desde Android.
 *   5. Continuidad operativa / Failsafe autónomo en lazo cerrado.
 * ============================================================================
 */

#include <Servo.h>
#include <SoftwareSerial.h>
#include <EEPROM.h>
#include <avr/sleep.h>

// --- Pines oficiales AgroSmart ---
const int PIN_TMP36   = A0;
const int PIN_HUM     = A1;
const int PIN_LDR     = A2;
const int PIN_BUZZER  = 8;
const int PIN_SERVO   = 9;
const int PIN_BT_RX   = 10;
const int PIN_BT_TX   = 11;
const int PIN_LED_UV  = 13;

// --- Seguridad y Protocolo ---
const char AUTH_TOKEN[] = "AGRO26";
const unsigned long LINK_OFFLINE_TIMEOUT_MS = 10000UL; // 10s sin PING -> modo offline con buffer

// --- Almacenamiento temporal (Buffer Circular en SRAM: 32 x 10 bytes = 320 bytes) ---
const uint8_t RING_BUFFER_SIZE = 32;
struct OfflineSample {
  int16_t tempC;
  uint8_t humedad;
  uint16_t nivelLuz;
  uint8_t flags; // bit0=servo, bit1=led, bit2=buzzer, bit3=manualMode
  uint16_t seq;
  uint16_t ageSec;
};

struct CriticalEepromRecord {
  uint16_t magic;
  int16_t lastAlertTemp;
  uint8_t lastAlertHum;
  uint32_t alertCounter;
};

OfflineSample ringBuffer[RING_BUFFER_SIZE];
uint8_t ringHead = 0;
uint8_t ringCount = 0;

// --- Periféricos y Estado ---
SoftwareSerial btSerial(PIN_BT_RX, PIN_BT_TX);
Servo servoTragaluz;

bool modoManual = false;
bool manualServo = false;
bool manualLed = false;
bool buzzerSilenciado = false;
bool buzzerTest = false;
bool appConectada = false;

unsigned long intervaloMuestreoMs = 1500UL; // NORMAL=1500, ECO=5000, LOW=10000
unsigned long ultimoMuestreoMs = 0UL;
unsigned long ultimoHeartbeatMs = 0UL;
unsigned long ultimaEepromMs = 0UL;
const unsigned long EEPROM_MIN_INTERVAL_MS = 60000UL; // Protección desgaste EEPROM (100k ciclos)
bool alertaCriticaActiva = false;
uint16_t secuenciaTx = 0;

// Buffers de recepción serial (sin String dinámico para evitar fragmentación de SRAM)
char rxBufBt[96];
uint8_t rxIdxBt = 0;
bool rxInFrameBt = false;

char rxBufUsb[96];
uint8_t rxIdxUsb = 0;
bool rxInFrameUsb = false;

// ============================================================================
// CRC-8 SMBus (Polinomio 0x07, Init 0x00) - Idéntico bit a bit a Android Kotlin
// ============================================================================
uint8_t crc8_calc(const char* data) {
  uint8_t crc = 0x00;
  while (*data) {
    crc ^= (uint8_t)(*data++);
    for (uint8_t bit = 0; bit < 8; bit++) {
      if (crc & 0x80) {
        crc = (uint8_t)((crc << 1) ^ 0x07);
      } else {
        crc = (uint8_t)(crc << 1);
      }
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

bool parseHexByte(const char* hexStr, uint8_t& out) {
  int8_t hi = hexNibble(hexStr[0]);
  int8_t lo = hexNibble(hexStr[1]);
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

void sendFramedLine(const char* payload) {
  uint8_t crc = crc8_calc(payload);
  char frame[120];
  snprintf(frame, sizeof(frame), "<%s*CK:%02X>", payload, crc);
  btSerial.println(frame);
  Serial.println(frame); // Espejo USB para depuración / Tinkercad
}

void sendAck(const char* cmdCode, const char* status, int seq) {
  char payload[80];
  snprintf(payload, sizeof(payload), "ACK:%s,%s,SEQ:%d", cmdCode, status, seq);
  sendFramedLine(payload);
}

// ============================================================================
// Gestión de Buffer Circular Offline en SRAM y Persistencia Crítica en EEPROM
// ============================================================================
void pushOfflineSample(int tempC, int hum, int luz, bool servoOpen, bool ledOn, bool buzzerOn, uint16_t seq) {
  uint8_t idx = (ringHead + ringCount) % RING_BUFFER_SIZE;
  if (ringCount == RING_BUFFER_SIZE) {
    // Política FIFO circular: sobrescribe el más antiguo
    ringHead = (ringHead + 1) % RING_BUFFER_SIZE;
  } else {
    ringCount++;
  }
  uint8_t flags = 0;
  if (servoOpen) flags |= 0x01;
  if (ledOn) flags |= 0x02;
  if (buzzerOn) flags |= 0x04;
  if (modoManual) flags |= 0x08;

  ringBuffer[idx].tempC = (int16_t)tempC;
  ringBuffer[idx].humedad = (uint8_t)hum;
  ringBuffer[idx].nivelLuz = (uint16_t)luz;
  ringBuffer[idx].flags = flags;
  ringBuffer[idx].seq = seq;
  ringBuffer[idx].ageSec = (uint16_t)(millis() / 1000UL);
}

void flushOfflineBufferToApp() {
  char payload[96];
  while (ringCount > 0) {
    OfflineSample s = ringBuffer[ringHead];
    ringHead = (ringHead + 1) % RING_BUFFER_SIZE;
    ringCount--;

    bool servoOpen = (s.flags & 0x01) != 0;
    bool ledOn = (s.flags & 0x02) != 0;
    bool buzzerOn = (s.flags & 0x04) != 0;
    char modeChar = ((s.flags & 0x08) != 0) ? 'M' : 'A';

    snprintf(
      payload, sizeof(payload),
      "BUF:T:%d,H:%u,L:%u,M:%c,S:%d,U:%d,B:%d,SEQ:%u",
      s.tempC, s.humedad, s.nivelLuz, modeChar,
      servoOpen ? 1 : 0, ledOn ? 1 : 0, buzzerOn ? 1 : 0, s.seq
    );
    sendFramedLine(payload);
    delay(40); // Espaciado seguro a 9600 bps para evitar saturación UART
  }
}

void persistCriticalAlertEeprom(int tempC, int hum) {
  CriticalEepromRecord rec;
  EEPROM.get(0, rec);
  if (rec.magic != 0xA626) {
    rec.magic = 0xA626;
    rec.alertCounter = 0;
  }
  rec.lastAlertTemp = (int16_t)tempC;
  rec.lastAlertHum = (uint8_t)hum;
  rec.alertCounter++;
  EEPROM.put(0, rec);
}

// ============================================================================
// Procesamiento Seguro de Comandos Entrantes (<CMD:...,SEQ:n,TOK:AGRO26*CK:XX>)
// ============================================================================
void processCommandFrame(char* inner) {
  char* ckPtr = strstr(inner, "*CK:");
  if (ckPtr == NULL || strlen(ckPtr) < 6) {
    sendAck("PARSE", "ERR_NO_CRC", 0);
    return;
  }

  *ckPtr = '\0'; // Separa payload de checksum
  uint8_t rxCrc = 0;
  if (!parseHexByte(ckPtr + 4, rxCrc)) {
    sendAck("CRC", "ERR_CRC_FMT", 0);
    return;
  }
  uint8_t calcCrc = crc8_calc(inner);
  if (rxCrc != calcCrc) {
    sendAck("CRC", "ERR_CRC", 0);
    return;
  }

  if (strncmp(inner, "CMD:", 4) != 0) {
    return;
  }

  // Extraer código de comando, SEQ y TOK
  char* cmdStart = inner + 4;
  char* comma1 = strchr(cmdStart, ',');
  if (comma1 == NULL) return;
  *comma1 = '\0';

  int seq = 0;
  char* seqPtr = strstr(comma1 + 1, "SEQ:");
  if (seqPtr != NULL) {
    seq = atoi(seqPtr + 4);
  }

  if (!isTokenExactMatch(comma1 + 1)) {
    sendAck(cmdStart, "ERR_AUTH", seq);
    return;
  }

  // Comando autenticado y con CRC-8 verificado: refresca estado de enlace
  appConectada = true;
  ultimoHeartbeatMs = millis();

  if (strcmp(cmdStart, "MODE:AUTO") == 0) {
    modoManual = false;
    buzzerSilenciado = false;
    buzzerTest = false;
    sendAck(cmdStart, "OK", seq);
  } else if (strcmp(cmdStart, "MODE:MANUAL") == 0) {
    modoManual = true;
    sendAck(cmdStart, "OK", seq);
  } else if (strcmp(cmdStart, "SERVO:OPEN") == 0) {
    modoManual = true;
    manualServo = true;
    servoTragaluz.write(90);
    sendAck(cmdStart, "OK", seq);
  } else if (strcmp(cmdStart, "SERVO:CLOSE") == 0) {
    modoManual = true;
    manualServo = false;
    servoTragaluz.write(0);
    sendAck(cmdStart, "OK", seq);
  } else if (strcmp(cmdStart, "LED:ON") == 0) {
    modoManual = true;
    manualLed = true;
    digitalWrite(PIN_LED_UV, HIGH);
    sendAck(cmdStart, "OK", seq);
  } else if (strcmp(cmdStart, "LED:OFF") == 0) {
    modoManual = true;
    manualLed = false;
    digitalWrite(PIN_LED_UV, LOW);
    sendAck(cmdStart, "OK", seq);
  } else if (strcmp(cmdStart, "BUZZER:MUTE") == 0) {
    buzzerSilenciado = true;
    buzzerTest = false;
    noTone(PIN_BUZZER);
    sendAck(cmdStart, "OK", seq);
  } else if (strcmp(cmdStart, "BUZZER:TEST") == 0) {
    buzzerSilenciado = false;
    buzzerTest = true;
    tone(PIN_BUZZER, 1000, 300);
    sendAck(cmdStart, "OK", seq);
  } else if (strcmp(cmdStart, "POWER:NORMAL") == 0) {
    intervaloMuestreoMs = 1500UL;
    sendAck(cmdStart, "OK", seq);
  } else if (strcmp(cmdStart, "POWER:ECO") == 0) {
    intervaloMuestreoMs = 5000UL;
    sendAck(cmdStart, "OK", seq);
  } else if (strcmp(cmdStart, "POWER:LOW") == 0) {
    intervaloMuestreoMs = 10000UL;
    sendAck(cmdStart, "OK", seq);
  } else if (strcmp(cmdStart, "SYNC_BUF:ALL") == 0) {
    sendAck(cmdStart, "OK", seq);
    flushOfflineBufferToApp();
  } else if (strcmp(cmdStart, "PING:STATUS") == 0) {
    sendAck(cmdStart, "OK", seq);
  } else if (strcmp(cmdStart, "FAILSAFE:RESET") == 0) {
    modoManual = false;
    buzzerSilenciado = false;
    buzzerTest = false;
    sendAck(cmdStart, "OK", seq);
  } else {
    sendAck(cmdStart, "ERR_UNKNOWN", seq);
  }
}

void feedRxChar(char c, char* buf, uint8_t& idx, bool& inFrame, uint8_t bufSize) {
  if (c == '<') {
    inFrame = true;
    idx = 0;
  } else if (c == '>' && inFrame) {
    buf[idx] = '\0';
    inFrame = false;
    processCommandFrame(buf);
  } else if (inFrame) {
    if (idx < bufSize - 1) {
      buf[idx++] = c;
    } else {
      // Protección anti desbordamiento de búfer (ISO 27400)
      inFrame = false;
      idx = 0;
    }
  }
}

// ============================================================================
// Optimización de Energía AVR: modo IDLE entre ciclos no bloqueantes
// ============================================================================
void enterLowPowerIdle() {
  set_sleep_mode(SLEEP_MODE_IDLE);
  sleep_enable();
  sleep_mode(); // Se despierta con cualquier interrupción (Timer0 millis, UART RX, SoftwareSerial PCINT)
  sleep_disable();
}

void setup() {
  Serial.begin(9600);
  btSerial.begin(9600);

  pinMode(PIN_LED_UV, OUTPUT);
  pinMode(PIN_BUZZER, OUTPUT);
  servoTragaluz.attach(PIN_SERVO);
  servoTragaluz.write(0);
  digitalWrite(PIN_LED_UV, LOW);
  noTone(PIN_BUZZER);

  ultimoHeartbeatMs = millis();
  Serial.println(F("[AGROSMART U3] Nodo Integrado Iniciado (9600 bps, CRC-8, Buffer 32 slots, IDLE Power)"));
}

void loop() {
  // 1. Lectura continua no bloqueante de comandos desde HC-05 y USB Serial
  while (btSerial.available() > 0) {
    feedRxChar((char)btSerial.read(), rxBufBt, rxIdxBt, rxInFrameBt, sizeof(rxBufBt));
  }
  while (Serial.available() > 0) {
    feedRxChar((char)Serial.read(), rxBufUsb, rxIdxUsb, rxInFrameUsb, sizeof(rxBufUsb));
  }

  unsigned long now = millis();

  // 2. Detección de pérdida de enlace con la app Android (Plan de Contingencia)
  if (appConectada && (now - ultimoHeartbeatMs > LINK_OFFLINE_TIMEOUT_MS)) {
    appConectada = false;
    modoManual = false; // Retorno automático a control autónomo seguro
    buzzerTest = false;
  }

  // 3. Planificador no bloqueante de muestreo, actuación y transmisión serial
  if (now - ultimoMuestreoMs >= intervaloMuestreoMs) {
    ultimoMuestreoMs = now;

    // Adquisición de sensores (misma calibración de Ev1)
    int lecturaTmp = analogRead(PIN_TMP36);
    float voltaje = lecturaTmp * (5.0f / 1024.0f);
    int tempC = (int)((voltaje - 0.5f) * 100.0f);
    tempC = constrain(tempC, -40, 85);

    int lecturaHum = analogRead(PIN_HUM);
    int humedad = map(lecturaHum, 0, 1023, 0, 100);
    humedad = constrain(humedad, 0, 100);

    int nivelLuz = analogRead(PIN_LDR);
    nivelLuz = constrain(nivelLuz, 0, 1023);

    // Reglas ciberfísicas (Modo AUTO vs override MANUAL)
    bool abrirServo = modoManual ? manualServo : (tempC > 28 || humedad > 75);
    bool encenderLed = modoManual ? manualLed : (nivelLuz < 300);
    bool alertaBuzzer = buzzerTest || (!buzzerSilenciado && (tempC < 10 || tempC > 38));

    servoTragaluz.write(abrirServo ? 90 : 0);
    digitalWrite(PIN_LED_UV, encenderLed ? HIGH : LOW);
    bool tempCritica = (tempC < 10 || tempC > 38);
    if (alertaBuzzer) {
      tone(PIN_BUZZER, 1000, 200);
    } else {
      noTone(PIN_BUZZER);
    }
    if (tempCritica) {
      if (!alertaCriticaActiva || (now - ultimaEepromMs >= EEPROM_MIN_INTERVAL_MS)) {
        persistCriticalAlertEeprom(tempC, humedad);
        ultimaEepromMs = now;
        alertaCriticaActiva = true;
      }
    } else {
      alertaCriticaActiva = false;
    }

    secuenciaTx = (secuenciaTx + 1) % 10000;

    // Emisión de trama protegida con CRC-8
    char payload[92];
    snprintf(
      payload, sizeof(payload),
      "T:%d,H:%d,L:%d,M:%c,S:%d,U:%d,B:%d,SEQ:%u",
      tempC, humedad, nivelLuz,
      modoManual ? 'M' : 'A',
      abrirServo ? 1 : 0,
      encenderLed ? 1 : 0,
      alertaBuzzer ? 1 : 0,
      secuenciaTx
    );
    sendFramedLine(payload);

    // Si no hay confirmación reciente de la app, respalda la muestra en el buffer circular SRAM
    if (!appConectada) {
      pushOfflineSample(tempC, humedad, nivelLuz, abrirServo, encenderLed, alertaBuzzer, secuenciaTx);
    }
  }

  // 4. Ahorro energético: CPU entra en IDLE mientras espera el siguiente tick o byte UART
  enterLowPowerIdle();
}
