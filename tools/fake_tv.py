#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
fake_tv.py —— 在电脑上模拟一台 DLNA 电视（MediaRenderer），用来测「黄果纯净版」的投屏。

不需要第三方库，Python 3.8+ 直接跑。

它能做的事：
  * SSDP 发现：监听 239.255.255.250:1900，回应 M-SEARCH（MediaRenderer /
    AVTransport / rootdevice / ssdp:all 四种 ST，和 App 里发的一致）
  * 设备描述 /desc.xml，里面同时给出 AVTransport、RenderingControl、
    ConnectionManager 三个 service，和真电视结构一样
  * AVTransport：SetAVTransportURI / Play / Pause / Stop / Seek /
    GetTransportInfo / GetPositionInfo / GetMediaInfo / GetTransportSettings /
    GetCurrentTransportActions
  * RenderingControl：GetVolume / SetVolume / GetMute / SetMute
  * 把 App 发来的每条 SOAP 指令、推过来的播放地址打到控制台
  * 浏览器打开 http://本机IP:18800/ 能看实时状态（播放/暂停/进度/音量/地址）

用法：
    python fake_tv.py
    python fake_tv.py --port 18800 --duration 300 --name "客厅电视"
    python fake_tv.py --open            # 收到地址后自动用 ffplay 打开，验证流能不能解

默认值：端口 18800、时长 5 分钟（App 不知道真实时长，随便给一个，进度条能动就行）、
设备名「Fake TV (Huangguo)」。
"""

import argparse
import glob
import html
import json
import os
import re
import shutil
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, quote, urlparse

# ---------------------------------------------------------------- 常量

DEVICE_UUID = "uuid:8f2a3c71-5b3e-4d20-9c11-7a5e0f6b9d31"
SVC_AVT = "urn:schemas-upnp-org:service:AVTransport:1"
SVC_RCS = "urn:schemas-upnp-org:service:RenderingControl:1"
SVC_CMS = "urn:schemas-upnp-org:service:ConnectionManager:1"

SSDP_ADDR = "239.255.255.250"
SSDP_PORT = 1900

DEFAULT_PORT = 18800
DEFAULT_DURATION = 300.0
DEFAULT_NAME = "Fake TV (Huangguo)"

# 小米电视（MIUI TV）的私有 service 与服务器标识，抓包实测值
MI_RCONTROL = "urn:mi-com:service:RController:1"
MI_DEVICE = "urn:schemas-mi-com:device:MiTV:1"
MI_SERVER = "Linux/3.14.29 HTTP/1.0 X-User-Agent: redsonic"
MI_MANUFACTURER = "Xiaomi"
MI_MODEL = "MiTV"
MI_PORT = 49152   # 小米电视的 HTTP/设备描述端口

# 运行期由命令行决定
MI_MODE = False
MANUFACTURER = "Local Lab"
SERVER_HEADER = "Linux/1.0 UPnP/1.0 FakeTV/1.0"


# ---------------------------------------------------------------- 时间工具

def dt_to_sec(s):
    """'00:05:12.345' / '1:02:03' / '12' → 秒"""
    s = (s or "").strip()
    if not s:
        return 0.0
    m = re.match(r"^(?:(\d+):)?(\d{1,2}):(\d{1,2}(?:\.\d+)?)$", s)
    if m:
        h = int(m.group(1) or 0)
        mi = int(m.group(2))
        se = float(m.group(3))
        return h * 3600 + mi * 60 + se
    try:
        return float(s)
    except Exception:
        return 0.0


def sec_to_dt(sec):
    """秒 → 'HH:MM:SS'"""
    sec = max(0, int(sec))
    return "%02d:%02d:%02d" % (sec // 3600, (sec % 3600) // 60, sec % 60)


# ---------------------------------------------------------------- 播放状态

class State:
    """假电视的 AVTransport 状态机。PLAYING 时进度按真实时间前进。"""

    def __init__(self, duration):
        self.lock = threading.RLock()
        self.duration = float(duration)
        self.uri = ""
        self.meta = ""
        self.title = ""
        self.state = "STOPPED"          # STOPPED / PLAYING / PAUSED_PLAYBACK / TRANSITIONING
        self.pos = 0.0
        self.rate_at = time.time()
        self.volume = 30
        self.mute = False
        self.last_action = ""
        self.last_at = 0.0
        self.call_count = 0

    # --- 内部：把「playing 期间流逝的时间」结算进 pos ---
    def _settle(self):
        now = time.time()
        if self.state == "PLAYING":
            self.pos += now - self.rate_at
            if self.duration > 0:
                self.pos = min(self.pos, self.duration)
        self.rate_at = now

    def position(self):
        with self.lock:
            if self.state == "PLAYING":
                p = self.pos + (time.time() - self.rate_at)
                if self.duration > 0:
                    p = min(p, self.duration)
                return p
            return self.pos

    # --- 状态变更 ---
    def set_uri(self, uri, meta):
        with self.lock:
            self._settle()
            self.uri = uri or ""
            self.meta = meta or ""
            self.pos = 0.0
            self.state = "STOPPED" if not self.uri else "TRANSITIONING"
            if self.uri:
                # 真电视拿到 URI 后通常自动进 PAUSED 或 PLAYING，这里跟 App 的 Play 走
                self.state = "PAUSED_PLAYBACK"

    def play(self):
        with self.lock:
            self._settle()
            if self.uri:
                self.state = "PLAYING"

    def pause(self):
        with self.lock:
            self._settle()
            if self.state == "PLAYING":
                self.state = "PAUSED_PLAYBACK"

    def stop(self):
        with self.lock:
            self._settle()
            self.pos = 0.0
            self.state = "STOPPED"

    def seek(self, sec):
        with self.lock:
            self._settle()
            self.pos = max(0.0, sec)
            if self.duration > 0:
                self.pos = min(self.pos, self.duration)

    def set_volume(self, v):
        with self.lock:
            self.volume = max(0, min(100, int(v)))

    def touch(self, action):
        with self.lock:
            self.last_action = action
            self.last_at = time.time()
            self.call_count += 1

    def snapshot(self):
        with self.lock:
            return {
                "state": self.state,
                "position": round(self.position(), 1),
                "position_text": sec_to_dt(self.position()),
                "duration_text": sec_to_dt(self.duration),
                "uri": self.uri,
                "volume": self.volume,
                "mute": self.mute,
                "last_action": self.last_action,
                "calls": self.call_count,
            }


STATE = None      # type: State
DEVICE_NAME = DEFAULT_NAME
HTTP_PORT = DEFAULT_PORT
AUTO_OPEN = False


# ---------------------------------------------------------------- 本机 IP

def local_ips():
    """尽力枚举本机所有 IPv4 地址，用来逐块网卡加入组播组。"""
    ips = set()
    try:
        host = socket.gethostname()
        for info in socket.getaddrinfo(host, None, socket.AF_INET, socket.SOCK_DGRAM):
            ips.add(info[4][0])
    except Exception:
        pass
    # 默认出口 IP（最可能是 Wi-Fi / 有线那块）
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.settimeout(0.6)
        s.connect(("8.8.8.8", 80))
        ips.add(s.getsockname()[0])
        s.close()
    except Exception:
        pass
    # 对端在哪个网段就用哪块网卡的 IP 回 LOCATION，这里先留全量，
    # 真正取值在 local_ip_for() 里按对端地址算
    return {ip for ip in ips if not ip.startswith("127.")}


def local_ip_for(peer_ip):
    """返回「能通路到 peer_ip」的那块网卡的本地 IP；算不出来就退回默认出口。"""
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.settimeout(0.6)
        s.connect((peer_ip, 9))
        ip = s.getsockname()[0]
        s.close()
        return ip
    except Exception:
        pass
    ips = sorted(local_ips())
    return ips[0] if ips else "127.0.0.1"


# ---------------------------------------------------------------- 设备描述

def device_xml(ip, port):
    model_name = MI_MODEL if MI_MODE else "FakeTV"
    model_desc = ("Xiaomi TV DLNA Renderer" if MI_MODE
                  else "DLNA MediaRenderer for casting test")
    model_num = "MI-1" if MI_MODE else "1.0"
    serial = "MI-0001" if MI_MODE else "FT-0001"
    # 小米电视的描述里还挂着一个自家遥控服务，真机有，照着给上
    extra_service = ""
    if MI_MODE:
        extra_service = """
      <service>
        <serviceType>%s</serviceType>
        <serviceId>urn:mi-com:serviceId:RController</serviceId>
        <SCPDURL>/scpd/rc.xml</SCPDURL>
        <controlURL>/ctl/rc</controlURL>
        <eventSubURL>/evt/rc</eventSubURL>
      </service>""" % MI_RCONTROL
    return """<?xml version="1.0" encoding="utf-8"?>
<root xmlns="urn:schemas-upnp-org:device-1-0" xmlns:dlna="urn:schemas-dlna-org:device-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <device>
    <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
    <friendlyName>%s</friendlyName>
    <manufacturer>%s</manufacturer>
    <manufacturerURL>http://127.0.0.1/</manufacturerURL>
    <modelDescription>%s</modelDescription>
    <modelName>%s</modelName>
    <modelNumber>%s</modelNumber>
    <serialNumber>%s</serialNumber>
    <UDN>%s</UDN>
    <dlna:X_DLNADOC>DMR-1.50</dlna:X_DLNADOC>
    <serviceList>
      <service>
        <serviceType>%s</serviceType>
        <serviceId>urn:upnp-org:serviceId:AVTransport</serviceId>
        <SCPDURL>/scpd/avt.xml</SCPDURL>
        <controlURL>/ctl/avt</controlURL>
        <eventSubURL>/evt/avt</eventSubURL>
      </service>
      <service>
        <serviceType>%s</serviceType>
        <serviceId>urn:upnp-org:serviceId:RenderingControl</serviceId>
        <SCPDURL>/scpd/rcs.xml</SCPDURL>
        <controlURL>/ctl/rcs</controlURL>
        <eventSubURL>/evt/rcs</eventSubURL>
      </service>
      <service>
        <serviceType>%s</serviceType>
        <serviceId>urn:upnp-org:serviceId:ConnectionManager</serviceId>
        <SCPDURL>/scpd/cms.xml</SCPDURL>
        <controlURL>/ctl/cms</controlURL>
        <eventSubURL>/evt/cms</eventSubURL>
      </service>%s
    </serviceList>
  </device>
</root>
""" % (escape_xml(DEVICE_NAME), escape_xml(MANUFACTURER), escape_xml(model_desc),
       model_name, model_num, serial, DEVICE_UUID,
       SVC_AVT, SVC_RCS, SVC_CMS, extra_service)


def escape_xml(s):
    if s is None:
        return ""
    return (str(s).replace("&", "&amp;").replace("<", "&lt;")
            .replace(">", "&gt;").replace('"', "&quot;").replace("'", "&apos;"))


SCPD_AVT = """<?xml version="1.0" encoding="utf-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>
    <action><name>SetAVTransportURI</name>
      <argumentList>
        <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
        <argument><name>CurrentURI</name><direction>in</direction><relatedStateVariable>AVTransportURI</relatedStateVariable></argument>
        <argument><name>CurrentURIMetaData</name><direction>in</direction><relatedStateVariable>AVTransportURIMetaData</relatedStateVariable></argument>
      </argumentList>
    </action>
    <action><name>Play</name>
      <argumentList>
        <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
        <argument><name>Speed</name><direction>in</direction><relatedStateVariable>TransportPlaySpeed</relatedStateVariable></argument>
      </argumentList>
    </action>
    <action><name>Pause</name>
      <argumentList>
        <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      </argumentList>
    </action>
    <action><name>Stop</name>
      <argumentList>
        <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      </argumentList>
    </action>
    <action><name>Seek</name>
      <argumentList>
        <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
        <argument><name>Unit</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_SeekMode</relatedStateVariable></argument>
        <argument><name>Target</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_SeekTarget</relatedStateVariable></argument>
      </argumentList>
    </action>
    <action><name>GetTransportInfo</name>
      <argumentList>
        <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
        <argument><name>CurrentTransportState</name><direction>out</direction><relatedStateVariable>TransportState</relatedStateVariable></argument>
        <argument><name>CurrentTransportStatus</name><direction>out</direction><relatedStateVariable>TransportStatus</relatedStateVariable></argument>
        <argument><name>CurrentSpeed</name><direction>out</direction><relatedStateVariable>TransportPlaySpeed</relatedStateVariable></argument>
      </argumentList>
    </action>
    <action><name>GetPositionInfo</name>
      <argumentList>
        <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
        <argument><name>Track</name><direction>out</direction><relatedStateVariable>CurrentTrack</relatedStateVariable></argument>
        <argument><name>TrackDuration</name><direction>out</direction><relatedStateVariable>CurrentTrackDuration</relatedStateVariable></argument>
        <argument><name>TrackMetaData</name><direction>out</direction><relatedStateVariable>CurrentTrackMetaData</relatedStateVariable></argument>
        <argument><name>TrackURI</name><direction>out</direction><relatedStateVariable>CurrentTrackURI</relatedStateVariable></argument>
        <argument><name>RelTime</name><direction>out</direction><relatedStateVariable>RelativeTimePosition</relatedStateVariable></argument>
        <argument><name>AbsTime</name><direction>out</direction><relatedStateVariable>AbsoluteTimePosition</relatedStateVariable></argument>
        <argument><name>RelCount</name><direction>out</direction><relatedStateVariable>RelativeCounterPosition</relatedStateVariable></argument>
        <argument><name>AbsCount</name><direction>out</direction><relatedStateVariable>AbsoluteCounterPosition</relatedStateVariable></argument>
      </argumentList>
    </action>
    <action><name>GetMediaInfo</name>
      <argumentList>
        <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
        <argument><name>NrTracks</name><direction>out</direction><relatedStateVariable>NumberOfTracks</relatedStateVariable></argument>
        <argument><name>MediaDuration</name><direction>out</direction><relatedStateVariable>CurrentMediaDuration</relatedStateVariable></argument>
        <argument><name>CurrentURI</name><direction>out</direction><relatedStateVariable>AVTransportURI</relatedStateVariable></argument>
        <argument><name>CurrentURIMetaData</name><direction>out</direction><relatedStateVariable>AVTransportURIMetaData</relatedStateVariable></argument>
        <argument><name>NextURI</name><direction>out</direction><relatedStateVariable>NextAVTransportURI</relatedStateVariable></argument>
        <argument><name>NextURIMetaData</name><direction>out</direction><relatedStateVariable>NextAVTransportURIMetaData</relatedStateVariable></argument>
        <argument><name>PlayMedium</name><direction>out</direction><relatedStateVariable>PlaybackStorageMedium</relatedStateVariable></argument>
        <argument><name>RecordMedium</name><direction>out</direction><relatedStateVariable>RecordStorageMedium</relatedStateVariable></argument>
        <argument><name>WriteStatus</name><direction>out</direction><relatedStateVariable>RecordMediumWriteStatus</relatedStateVariable></argument>
      </argumentList>
    </action>
    <action><name>GetTransportSettings</name>
      <argumentList>
        <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
        <argument><name>PlayMode</name><direction>out</direction><relatedStateVariable>CurrentPlayMode</relatedStateVariable></argument>
        <argument><name>RecQualityMode</name><direction>out</direction><relatedStateVariable>CurrentRecordQualityMode</relatedStateVariable></argument>
      </argumentList>
    </action>
    <action><name>GetCurrentTransportActions</name>
      <argumentList>
        <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
        <argument><name>Actions</name><direction>out</direction><relatedStateVariable>CurrentTransportActions</relatedStateVariable></argument>
      </argumentList>
    </action>
  </actionList>
  <serviceStateTable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_InstanceID</name><dataType>ui4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>AVTransportURI</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>AVTransportURIMetaData</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>NextAVTransportURI</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>NextAVTransportURIMetaData</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>TransportState</name><dataType>string</dataType>
      <allowedValueList><allowedValue>STOPPED</allowedValue><allowedValue>PLAYING</allowedValue><allowedValue>PAUSED_PLAYBACK</allowedValue><allowedValue>TRANSITIONING</allowedValue></allowedValueList>
    </stateVariable>
    <stateVariable sendEvents="no"><name>TransportStatus</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>TransportPlaySpeed</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTrack</name><dataType>ui4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTrackDuration</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTrackMetaData</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTrackURI</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>RelativeTimePosition</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>AbsoluteTimePosition</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>RelativeCounterPosition</name><dataType>i4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>AbsoluteCounterPosition</name><dataType>i4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>NumberOfTracks</name><dataType>ui4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentMediaDuration</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>PlaybackStorageMedium</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>RecordStorageMedium</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>RecordMediumWriteStatus</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentPlayMode</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentRecordQualityMode</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTransportActions</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_SeekMode</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_SeekTarget</name><dataType>string</dataType></stateVariable>
  </serviceStateTable>
</scpd>
"""

SCPD_RCS = """<?xml version="1.0" encoding="utf-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>
    <action><name>GetVolume</name>
      <argumentList>
        <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
        <argument><name>Channel</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Channel</relatedStateVariable></argument>
        <argument><name>CurrentVolume</name><direction>out</direction><relatedStateVariable>Volume</relatedStateVariable></argument>
      </argumentList>
    </action>
    <action><name>SetVolume</name>
      <argumentList>
        <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
        <argument><name>Channel</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Channel</relatedStateVariable></argument>
        <argument><name>DesiredVolume</name><direction>in</direction><relatedStateVariable>Volume</relatedStateVariable></argument>
      </argumentList>
    </action>
    <action><name>GetMute</name>
      <argumentList>
        <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
        <argument><name>Channel</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Channel</relatedStateVariable></argument>
        <argument><name>CurrentMute</name><direction>out</direction><relatedStateVariable>Mute</relatedStateVariable></argument>
      </argumentList>
    </action>
    <action><name>SetMute</name>
      <argumentList>
        <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
        <argument><name>Channel</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Channel</relatedStateVariable></argument>
        <argument><name>DesiredMute</name><direction>in</direction><relatedStateVariable>Mute</relatedStateVariable></argument>
      </argumentList>
    </action>
  </actionList>
  <serviceStateTable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_InstanceID</name><dataType>ui4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_Channel</name><dataType>string</dataType>
      <allowedValueList><allowedValue>Master</allowedValue></allowedValueList>
    </stateVariable>
    <stateVariable sendEvents="no"><name>Volume</name><dataType>ui2</dataType><allowedValueRange><minimum>0</minimum><maximum>100</maximum><step>1</step></allowedValueRange></stateVariable>
    <stateVariable sendEvents="no"><name>Mute</name><dataType>boolean</dataType></stateVariable>
  </serviceStateTable>
</scpd>
"""

SCPD_CMS = """<?xml version="1.0" encoding="utf-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>
    <action><name>GetProtocolInfo</name>
      <argumentList>
        <argument><name>Source</name><direction>out</direction><relatedStateVariable>SourceProtocolInfo</relatedStateVariable></argument>
        <argument><name>Sink</name><direction>out</direction><relatedStateVariable>SinkProtocolInfo</relatedStateVariable></argument>
      </argumentList>
    </action>
    <action><name>GetCurrentConnectionIDs</name>
      <argumentList>
        <argument><name>ConnectionIDs</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_CurrentConnectionIDs</relatedStateVariable></argument>
      </argumentList>
    </action>
    <action><name>GetCurrentConnectionInfo</name>
      <argumentList>
        <argument><name>ConnectionID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_ConnectionID</relatedStateVariable></argument>
        <argument><name>RcsID</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_RcsID</relatedStateVariable></argument>
        <argument><name>AVTransportID</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_AVTransportID</relatedStateVariable></argument>
        <argument><name>ProtocolInfo</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_ProtocolInfo</relatedStateVariable></argument>
        <argument><name>PeerConnectionManager</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_ConnectionManager</relatedStateVariable></argument>
        <argument><name>PeerConnectionID</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_ConnectionID</relatedStateVariable></argument>
        <argument><name>Direction</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_Direction</relatedStateVariable></argument>
        <argument><name>Status</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_ConnectionStatus</relatedStateVariable></argument>
      </argumentList>
    </action>
  </actionList>
  <serviceStateTable>
    <stateVariable sendEvents="yes"><name>SourceProtocolInfo</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="yes"><name>SinkProtocolInfo</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_CurrentConnectionIDs</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_ConnectionID</name><dataType>i4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_RcsID</name><dataType>i4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_AVTransportID</name><dataType>i4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_ProtocolInfo</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_ConnectionManager</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_Direction</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_ConnectionStatus</name><dataType>string</dataType></stateVariable>
  </serviceStateTable>
</scpd>
"""

SINK_PROTOCOL = ("http-get:*:video/mp4:*,http-get:*:video/mpeg:*,"
                 "http-get:*:application/vnd.apple.mpegurl:*,"
                 "http-get:*:application/x-mpegURL:*,"
                 "http-get:*:video/mp2t:*,http-get:*:*:*")

# 小米自家的遥控服务：真机有这个 service，但投视频用不到它。
# 描述里给出一个空 actionList，客户端探测时不会报错。
SCPD_RC = """<?xml version="1.0" encoding="utf-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList></actionList>
  <serviceStateTable></serviceStateTable>
</scpd>
"""


# ---------------------------------------------------------------- SOAP

def arg_of(body, name):
    m = re.search(r"<" + name + r"(?:\s[^>]*)?>(.*?)</" + name + r">", body, re.S)
    if not m:
        return ""
    v = m.group(1).strip()
    if v.startswith("<![CDATA[") and v.endswith("]]>"):
        v = v[9:-3]
    return html.unescape(v)


def envelope(inner):
    return ('<?xml version="1.0" encoding="utf-8"?>'
            '<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" '
            's:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">'
            '<s:Body>' + inner + '</s:Body></s:Envelope>')


def fault(code, text):
    return ('<?xml version="1.0" encoding="utf-8"?>'
            '<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" '
            's:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>'
            '<s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring>'
            '<detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0">'
            '<errorCode>%d</errorCode><errorDescription>%s</errorDescription>'
            '</UPnPError></detail></s:Fault></s:Body></s:Envelope>'
            % (int(code), escape_xml(text)))


def resp(svc_type, action, inner):
    return envelope('<u:%sResponse xmlns:u="%s">%s</u:%sResponse>'
                    % (action, svc_type, inner, action))


def handle_avt(action, body):
    st = STATE
    if action == "SetAVTransportURI":
        uri = arg_of(body, "CurrentURI")
        meta = arg_of(body, "CurrentURIMetaData")
        st.set_uri(uri, meta)
        mt = re.search(r"<dc:title>(.*?)</dc:title>", meta, re.S)
        title = html.unescape(mt.group(1)).strip() if mt else ""
        log("  URI   : " + (uri if uri else "(清空)"))
        if title:
            log("  标题  : " + title)
        if uri:
            verify_hint(uri, title)
        return resp(SVC_AVT, action, "")

    if action == "Play":
        st.play()
        return resp(SVC_AVT, action, "")
    if action == "Pause":
        st.pause()
        return resp(SVC_AVT, action, "")
    if action == "Stop":
        st.stop()
        return resp(SVC_AVT, action, "")
    if action == "Seek":
        unit = arg_of(body, "Unit") or "REL_TIME"
        target = arg_of(body, "Target")
        sec = dt_to_sec(target)
        st.seek(sec)
        log("  Seek  : %s %s → %.1fs" % (unit, target, sec))
        return resp(SVC_AVT, action, "")

    if action == "GetTransportInfo":
        return resp(SVC_AVT, action,
                    "<CurrentTransportState>%s</CurrentTransportState>"
                    "<CurrentTransportStatus>OK</CurrentTransportStatus>"
                    "<CurrentSpeed>1</CurrentSpeed>" % st.state)

    if action == "GetPositionInfo":
        pos = st.position()
        return resp(SVC_AVT, action,
                    "<Track>1</Track>"
                    "<TrackDuration>%s</TrackDuration>"
                    "<TrackMetaData>%s</TrackMetaData>"
                    "<TrackURI>%s</TrackURI>"
                    "<RelTime>%s</RelTime>"
                    "<AbsTime>%s</AbsTime>"
                    "<RelCount>2147483647</RelCount>"
                    "<AbsCount>2147483647</AbsCount>"
                    % (sec_to_dt(st.duration), escape_xml(st.meta),
                       escape_xml(st.uri), sec_to_dt(pos), sec_to_dt(pos)))

    if action == "GetMediaInfo":
        return resp(SVC_AVT, action,
                    "<NrTracks>%d</NrTracks>"
                    "<MediaDuration>%s</MediaDuration>"
                    "<CurrentURI>%s</CurrentURI>"
                    "<CurrentURIMetaData>%s</CurrentURIMetaData>"
                    "<NextURI></NextURI><NextURIMetaData></NextURIMetaData>"
                    "<PlayMedium>NETWORK</PlayMedium>"
                    "<RecordMedium>NOT_IMPLEMENTED</RecordMedium>"
                    "<WriteStatus>NOT_IMPLEMENTED</WriteStatus>"
                    % (1 if st.uri else 0, sec_to_dt(st.duration),
                       escape_xml(st.uri), escape_xml(st.meta)))

    if action == "GetTransportSettings":
        return resp(SVC_AVT, action,
                    "<PlayMode>NORMAL</PlayMode>"
                    "<RecQualityMode>NOT_IMPLEMENTED</RecQualityMode>")

    if action == "GetCurrentTransportActions":
        acts = "Play,Pause,Stop,Seek"
        return resp(SVC_AVT, action, "<Actions>%s</Actions>" % acts)

    return None


def handle_rcs(action, body):
    st = STATE
    if action == "GetVolume":
        return resp(SVC_RCS, action, "<CurrentVolume>%d</CurrentVolume>" % st.volume)
    if action == "SetVolume":
        v = arg_of(body, "DesiredVolume")
        try:
            st.set_volume(int(float(v)))
        except Exception:
            pass
        log("  音量  : %d" % st.volume)
        return resp(SVC_RCS, action, "")
    if action == "GetMute":
        return resp(SVC_RCS, action,
                    "<CurrentMute>%d</CurrentMute>" % (1 if st.mute else 0))
    if action == "SetMute":
        st.mute = arg_of(body, "DesiredMute").strip() in ("1", "true", "True")
        log("  静音  : %s" % ("开" if st.mute else "关"))
        return resp(SVC_RCS, action, "")
    return None


def handle_cms(action, body):
    if action == "GetProtocolInfo":
        return resp(SVC_CMS, action,
                    "<Source></Source><Sink>%s</Sink>" % escape_xml(SINK_PROTOCOL))
    if action == "GetCurrentConnectionIDs":
        return resp(SVC_CMS, action, "<ConnectionIDs>0</ConnectionIDs>")
    if action == "GetCurrentConnectionInfo":
        return resp(SVC_CMS, action,
                    "<RcsID>0</RcsID><AVTransportID>0</AVTransportID>"
                    "<ProtocolInfo></ProtocolInfo>"
                    "<PeerConnectionManager></PeerConnectionManager>"
                    "<PeerConnectionID>-1</PeerConnectionID>"
                    "<Direction>Input</Direction><Status>OK</Status>")
    return None


# ---------------------------------------------------------------- 控制台

def log(msg):
    print(msg, flush=True)


def is_admin():
    """Windows 下判断是否管理员；非 Windows 返回 None。"""
    if not sys.platform.startswith("win"):
        return None
    try:
        import ctypes
        return bool(ctypes.windll.shell32.IsUserAnAdmin())
    except Exception:
        return None


def verify_hint(uri, title=""):
    """先把上游探一下（判断源本身是否有效），再把地址丢给本机播放器。"""
    probe_upstream(uri)
    if AUTO_OPEN:
        threading.Thread(target=lambda: open_with_player(uri, title),
                         daemon=True).start()
    else:
        log("  没找到 PotPlayer / ffplay / vlc，看不到画面。装一个就行：")
        log("    winget install --id=Gyan.FFmpeg -e")


def probe_upstream(uri):
    """拉一下上游清单，把状态码和前几行打出来：源挂了还是播放器的问题一眼能分。"""
    try:
        req = urllib.request.Request(uri, headers={
            "User-Agent": "Huangguo/1.0 (Android)",
            "Accept": "*/*",
        })
        with urllib.request.urlopen(req, timeout=8) as r:
            body = r.read(300).decode("utf-8", "replace")
            code = getattr(r, "status", 200)
        kind = "m3u8" if body.lstrip().startswith("#EXTM3U") else "其他"
        log("  源自检: HTTP %s，%s，%d 字节起" % (code, kind, len(body)))
        first = [ln for ln in body.splitlines() if ln.strip()][:3]
        for ln in first:
            log("    " + ln[:120])
    except Exception as e:
        log("  源自检失败: %s —— 这个地址本身可能已过期或被防盗链拦了" % e)


_player_proc = None
_player_lock = threading.Lock()


def open_with_player(uri, title=""):
    """用本机播放器打开推过来的地址。同一时间只留一个窗口，反复投屏不会开一堆。

    PotPlayer 自己的 HLS 实现对 AES-128 加密的源支持不好，直接喂 m3u8 会报
    「服务器已关闭或地址错误」。所以先用 ffmpeg 把上游转成本地 MPEG-TS
    （http://127.0.0.1:端口/live.ts?u=...），PotPlayer 播这个明文流就稳了。
    找不到 ffmpeg 时退化成直接给原始地址。
    """
    global _player_proc
    name, exe = find_player()
    if not exe:
        log("  没找到 PotPlayer / ffplay / vlc，看不到画面。")
        log("    装 PotPlayer 或 ffmpeg 后重开本脚本即可自动播")
        log("    winget install --id=Gyan.FFmpeg -e")
        return
    with _player_lock:
        if _player_proc is not None and _player_proc.poll() is None:
            try:
                _player_proc.terminate()
            except Exception:
                pass
        try:
            if name == "ffplay":
                # ffplay（ffmpeg）自己能解 AES-128 HLS，直接播原地址还能拖进度
                _player_proc = subprocess.Popen(
                    [exe, "-autoexit", "-loglevel", "warning", uri])
                log("  已用 ffplay 打开原地址（可拖进度）")
                return
            ff = find_ffmpeg()
            if ff:
                live = "http://127.0.0.1:%d/live.ts?u=%s" % (
                    HTTP_PORT, quote(uri, safe=""))
                _player_proc = subprocess.Popen([exe, live])
                log("  已用 %s 打开本地转封装流：%s" % (name, live))
            else:
                m3u = os.path.join(tempfile.gettempdir(), "fake_tv_play.m3u")
                safe = (title or "投屏").replace("\r", " ").replace("\n", " ")
                with open(m3u, "w", encoding="utf-8", newline="") as f:
                    f.write("#EXTM3U\r\n#EXTINF:-1,%s\r\n%s\r\n" % (safe, uri))
                _player_proc = subprocess.Popen([exe, m3u])
                log("  没找到 ffmpeg，用 %s 直接开播放列表（加密源可能播不了）" % name)
        except Exception as e:
            log("  用 %s 打开失败：%s" % (name, e))


# PotPlayer 常见安装位置（D 盘自定义安装的人不少，先列几个）
_PLAYER_PATHS = [
    r"D:\PotPlayer\PotPlayerMini64.exe",
    r"D:\Program Files\DAUM\PotPlayer\PotPlayerMini64.exe",
    r"C:\Program Files\DAUM\PotPlayer\PotPlayerMini64.exe",
    r"C:\Program Files (x86)\DAUM\PotPlayer\PotPlayerMini64.exe",
    r"C:\Program Files\DAUM\PotPlayer\PotPlayerMini.exe",
    r"C:\Program Files (x86)\DAUM\PotPlayer\PotPlayerMini.exe",
]


def find_player():
    """按 PotPlayer → ffplay → vlc 的顺序找一个能播的，返回 (名字, 路径)。"""
    if sys.platform.startswith("win"):
        try:
            import winreg
            for hive in (winreg.HKEY_LOCAL_MACHINE, winreg.HKEY_CURRENT_USER):
                for sub in (r"SOFTWARE\DAUM\PotPlayer",
                            r"SOFTWARE\WOW6432Node\DAUM\PotPlayer"):
                    try:
                        with winreg.OpenKey(hive, sub) as k:
                            inst, _ = winreg.QueryValueEx(k, "InstallPath")
                        for exe in ("PotPlayerMini64.exe", "PotPlayerMini.exe"):
                            p = os.path.join(str(inst), exe)
                            if os.path.isfile(p):
                                return "PotPlayer", p
                    except Exception:
                        pass
        except Exception:
            pass
    for p in _PLAYER_PATHS:
        if os.path.isfile(p):
            return "PotPlayer", p
    for exe, label in (("PotPlayerMini64.exe", "PotPlayer"),
                       ("PotPlayerMini.exe", "PotPlayer"),
                       ("ffplay", "ffplay"),
                       ("vlc", "vlc")):
        p = shutil.which(exe)
        if p:
            return label, p
    local = os.environ.get("LOCALAPPDATA", "")
    if local:
        for exe, label in (("ffplay.exe", "ffplay"), ("vlc.exe", "vlc")):
            pat = os.path.join(local, "Microsoft", "WinGet", "Packages",
                               "*", "**", "bin", exe)
            hits = glob.glob(pat, recursive=True)
            if hits:
                return label, hits[0]
    return None, None


def find_ffmpeg():
    """找 ffmpeg.exe：PATH → ffplay 同目录 → winget 包目录。"""
    p = shutil.which("ffmpeg")
    if p:
        return p
    _, pl = find_player()
    if pl:
        cand = os.path.join(os.path.dirname(pl), "ffmpeg.exe")
        if os.path.isfile(cand):
            return cand
    local = os.environ.get("LOCALAPPDATA", "")
    if local:
        pat = os.path.join(local, "Microsoft", "WinGet", "Packages",
                           "Gyan.FFmpeg*", "**", "bin", "ffmpeg.exe")
        hits = glob.glob(pat, recursive=True)
        if hits:
            return hits[0]
    for cand in (r"C:\ffmpeg\bin\ffmpeg.exe",
                 r"D:\ffmpeg\bin\ffmpeg.exe",
                 r"C:\Program Files\ffmpeg\bin\ffmpeg.exe"):
        if os.path.isfile(cand):
            return cand
    return None


STATE_PAGE = """<!DOCTYPE html>
<html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Fake TV 状态</title>
<style>
*{box-sizing:border-box}
body{margin:0;padding:24px;background:#101012;color:#f2f2f4;
     font:15px/1.6 -apple-system,"Segoe UI","Microsoft YaHei",sans-serif}
h1{font-size:19px;margin:0 0 4px}
.sub{color:#8b8b93;font-size:13px;margin-bottom:20px}
.card{background:#1b1b1f;border-radius:16px;padding:18px 20px;margin-bottom:14px}
.row{display:flex;justify-content:space-between;padding:7px 0;
     border-bottom:1px solid #26262c;font-size:14px}
.row:last-child{border-bottom:0}
.k{color:#8b8b93}
.v{font-weight:600;text-align:right;max-width:62%;word-break:break-all}
.bar{height:6px;background:#2a2a31;border-radius:3px;overflow:hidden;margin:14px 0 6px}
.bar > i{display:block;height:100%;background:#f5a623;width:0}
.play{color:#4ade80}
.pause{color:#f5a623}
.stop{color:#8b8b93}
</style></head><body>
<h1>Fake TV · 模拟电视</h1>
<div class="sub">模拟电视接收端 · 每 1 秒刷新 · 本身不渲染画面</div>
<div class="card">
  <div class="row"><span class="k">状态</span><span class="v" id="state">-</span></div>
  <div class="bar"><i id="bar"></i></div>
  <div class="row"><span class="k">进度</span><span class="v" id="time">- / -</span></div>
  <div class="row"><span class="k">音量</span><span class="v" id="vol">-</span></div>
</div>
<div class="card">
  <div class="row"><span class="k">最近指令</span><span class="v" id="act">-</span></div>
  <div class="row"><span class="k">指令计数</span><span class="v" id="calls">0</span></div>
</div>
<div class="card">
  <div class="k" style="margin-bottom:8px">正在播的地址</div>
  <div id="uri" style="font-size:12.5px;color:#c9c9d1;word-break:break-all">-</div>
</div>
<script>
const CN={PLAYING:"播放中",PAUSED_PLAYBACK:"已暂停",STOPPED:"已停止",TRANSITIONING:"切换中"};
async function tick(){
  try{
    const r=await fetch("/state.json",{cache:"no-store"});
    const s=await r.json();
    const e=document.getElementById("state");
    e.textContent=CN[s.state]||s.state;
    e.className="v "+(s.state==="PLAYING"?"play":s.state==="PAUSED_PLAYBACK"?"pause":"stop");
    document.getElementById("time").textContent=s.position_text+" / "+s.duration_text;
    const d=parseFloat(s.duration_text.split(":").reduce((a,x)=>a*60+parseInt(x),0));
    const p=parseFloat(s.position);
    document.getElementById("bar").style.width=(d>0?Math.min(100,p/d*100):0)+"%";
    document.getElementById("vol").textContent=s.volume+"%"+(s.mute?" (静音)":"");
    document.getElementById("act").textContent=s.last_action||"-";
    document.getElementById("calls").textContent=s.calls;
    document.getElementById("uri").textContent=s.uri||"-";
  }catch(err){}
}
tick();setInterval(tick,1000);
</script></body></html>
"""


# ---------------------------------------------------------------- HTTP

class Handler(BaseHTTPRequestHandler):
    server_version = "FakeTV/1.0"
    sys_version = ""
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        pass

    def log_request(self, code="-", size="-"):
        # 只记非轮询的请求，方便确认手机到底有没有来拿设备描述
        p = getattr(self, "path", "")
        if p.startswith("/desc.xml") or p.startswith("/scpd/"):
            log("[%s] HTTP %s %s → %s  来自 %s"
                % (time.strftime("%H:%M:%S"), getattr(self, "command", "?"),
                   p, code, self.client_address[0]))

    def _send(self, code, body, ctype='text/xml; charset="utf-8"'):
        data = body.encode("utf-8") if isinstance(body, str) else body
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Connection", "close")
        self.send_header("EXT", "")
        self.send_header("Server", SERVER_HEADER)
        self.end_headers()
        try:
            self.wfile.write(data)
        except Exception:
            pass

    def do_GET(self):
        path = urlparse(self.path).path
        ip = self.connection.getsockname()[0]
        if path in ("/", "/index.html"):
            self._send(200, STATE_PAGE, "text/html; charset=utf-8")
        elif path == "/state.json":
            self._send(200, json.dumps(STATE.snapshot(), ensure_ascii=False),
                       "application/json; charset=utf-8")
        elif path == "/desc.xml":
            self._send(200, device_xml(ip, HTTP_PORT))
        elif path == "/scpd/avt.xml":
            self._send(200, SCPD_AVT)
        elif path == "/scpd/rcs.xml":
            self._send(200, SCPD_RCS)
        elif path == "/scpd/cms.xml":
            self._send(200, SCPD_CMS)
        elif path == "/scpd/rc.xml":
            self._send(200, SCPD_RC)
        elif path == "/live.ts":
            self.serve_live()
        else:
            self._send(404, "not found", "text/plain; charset=utf-8")

    def serve_live(self):
        """把上游 HLS 转成本地 MPEG-TS 直播流，给不支持加密 HLS 的播放器用。"""
        q = parse_qs(urlparse(self.path).query)
        src = (q.get("u") or [""])[0]
        if not src:
            self._send(400, "missing u", "text/plain; charset=utf-8")
            return
        ff = find_ffmpeg()
        if not ff:
            self._send(500, "ffmpeg not found", "text/plain; charset=utf-8")
            return
        log("[%s] 播放器开始拉本地流" % time.strftime("%H:%M:%S"))
        self.close_connection = True
        self.send_response(200)
        self.send_header("Content-Type", "video/mp2t")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Connection", "close")
        self.end_headers()
        proc = subprocess.Popen(
            [ff, "-hide_banner", "-loglevel", "error", "-i", src,
             "-c", "copy", "-f", "mpegts", "pipe:1"],
            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        sent = 0
        try:
            while True:
                buf = proc.stdout.read(32 * 1024)
                if not buf:
                    break
                self.wfile.write(buf)
                if sent == 0:
                    log("  首包已发出，播放器几秒内应该出画面")
                sent += len(buf)
        except Exception:
            pass
        finally:
            try:
                proc.kill()
            except Exception:
                pass
            log("  本地流结束，共转发 %.1f MB" % (sent / 1048576.0))

    def do_HEAD(self):
        self._send(200, "")

    def do_POST(self):
        path = urlparse(self.path).path
        try:
            length = int(self.headers.get("Content-Length") or 0)
        except Exception:
            length = 0
        body = self.rfile.read(length).decode("utf-8", "replace") if length else ""

        soap = self.headers.get("SOAPACTION") or ""
        m = re.search(r"#([A-Za-z0-9_]+)\s*\"?$", soap.strip())
        action = m.group(1) if m else ""
        if not action:
            m2 = re.search(r"<u:([A-Za-z0-9_]+)[\s>]", body)
            action = m2.group(1) if m2 else ""

        if not action:
            self._send(500, fault(401, "Invalid Action"))
            return

        STATE.touch(action)

        if path == "/ctl/avt":
            out = handle_avt(action, body)
        elif path == "/ctl/rcs":
            out = handle_rcs(action, body)
        elif path == "/ctl/cms":
            out = handle_cms(action, body)
        elif path == "/ctl/rc":
            # 小米遥控服务：只回空响应，投视频不经过这里
            out = resp(MI_RCONTROL, action, "")
        else:
            self._send(404, "not found", "text/plain; charset=utf-8")
            return

        if out is None:
            log("  !! 未实现的 action: %s (%s)" % (action, path))
            self._send(500, fault(401, "Invalid Action"))
            return

        # 轮询类指令太吵，只在状态变化时打一行；控制类指令全打
        if path == "/ctl/avt" and action in ("GetTransportInfo", "GetPositionInfo"):
            pass
        else:
            log("[%s] %s" % (time.strftime("%H:%M:%S"), action))

        self._send(200, out)


# ---------------------------------------------------------------- SSDP

def notify_thread(port):
    """主动广播 ssdp:alive。

    小米电视真机就是这么被看见的（不等客户端 M-SEARCH），
    只监听 NOTIFY 的客户端也能发现它。每 10 分钟一轮。
    """
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
    try:
        sock.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 2)
    except Exception:
        pass
    targets = [
        ("upnp:rootdevice", DEVICE_UUID + "::upnp:rootdevice"),
        (DEVICE_UUID, DEVICE_UUID),
        ("urn:schemas-upnp-org:device:MediaRenderer:1",
         DEVICE_UUID + "::urn:schemas-upnp-org:device:MediaRenderer:1"),
    ]
    if MI_MODE:
        targets.append((MI_DEVICE, DEVICE_UUID + "::" + MI_DEVICE))
        targets.append((MI_RCONTROL, DEVICE_UUID + "::" + MI_RCONTROL))
    while True:
        try:
            ip = local_ip_for("8.8.8.8")
            location = "http://%s:%d/desc.xml" % (ip, port)
            for nt, usn in targets:
                msg = ("NOTIFY * HTTP/1.1\r\n"
                       "HOST: %s:%d\r\n"
                       "CACHE-CONTROL: max-age=1800\r\n"
                       "LOCATION: %s\r\n"
                       "NT: %s\r\n"
                       "NTS: ssdp:alive\r\n"
                       "SERVER: %s\r\n"
                       "USN: %s\r\n\r\n"
                       % (SSDP_ADDR, SSDP_PORT, location, nt,
                          SERVER_HEADER, usn))
                sock.sendto(msg.encode("utf-8"), (SSDP_ADDR, SSDP_PORT))
        except Exception:
            pass
        time.sleep(600)


def ssdp_thread(port):
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    if hasattr(socket, "SO_REUSEPORT"):
        try:
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEPORT, 1)
        except Exception:
            pass
    try:
        sock.bind(("", SSDP_PORT))
    except OSError as e:
        log("")
        log("!! 绑定 UDP %d 失败：%s" % (SSDP_PORT, e))
        log("   Windows 上多半是系统的 SSDP Discovery 服务占着这个端口，先停掉：")
        log("     net stop SSDPSRV        (测完恢复: net start SSDPSRV)")
        log("   或者用管理员 PowerShell：")
        log("     Stop-Service SSDPSRV -Force")
        os._exit(2)

    # 逐块网卡加入组播组，只加 INADDR_ANY 在 Windows 上常常收不到
    joined = []
    for ip in sorted(local_ips()):
        try:
            mreq = struct.pack("4s4s", socket.inet_aton(SSDP_ADDR),
                               socket.inet_aton(ip))
            sock.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, mreq)
            joined.append(ip)
        except Exception:
            pass
    if not joined:
        try:
            mreq = struct.pack("4s4s", socket.inet_aton(SSDP_ADDR),
                               socket.inet_aton("0.0.0.0"))
            sock.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, mreq)
            joined.append("0.0.0.0")
        except Exception as e:
            log("!! 加入组播组失败：%s" % e)

    sock.settimeout(1.0)
    log("SSDP : 已加入组播 %s:1900  (%s)" % (SSDP_ADDR, ", ".join(joined)))
    log("")

    while True:
        try:
            data, addr = sock.recvfrom(4096)
        except socket.timeout:
            continue
        except Exception:
            continue
        text = data.decode("utf-8", "replace")
        if not text.upper().startswith("M-SEARCH"):
            continue
        st = ""
        for line in text.splitlines():
            if line.lower().startswith("st:"):
                st = line.split(":", 1)[1].strip()
                break
        if not st:
            continue
        reply_ip = local_ip_for(addr[0])
        replies = ssdp_replies(st, reply_ip, port)
        for r in replies:
            try:
                sock.sendto(r.encode("utf-8"), addr)
            except Exception:
                pass
        log("[%s] M-SEARCH  ST=%s  来自 %s → 回应 %d 条，LOCATION 用 %s:%d"
            % (time.strftime("%H:%M:%S"), st, addr[0], len(replies),
               reply_ip, port))


def ssdp_replies(st, ip, port):
    location = "http://%s:%d/desc.xml" % (ip, port)
    base = [
        ("upnp:rootdevice", DEVICE_UUID + "::upnp:rootdevice"),
        (DEVICE_UUID, DEVICE_UUID),
        ("urn:schemas-upnp-org:device:MediaRenderer:1",
         DEVICE_UUID + "::urn:schemas-upnp-org:device:MediaRenderer:1"),
        (SVC_AVT, DEVICE_UUID + "::" + SVC_AVT),
        (SVC_RCS, DEVICE_UUID + "::" + SVC_RCS),
        (SVC_CMS, DEVICE_UUID + "::" + SVC_CMS),
    ]
    if MI_MODE:
        # 小米电视除标准三件套外还挂自家两个标识，真机抓包能看到
        base.append((MI_DEVICE, DEVICE_UUID + "::" + MI_DEVICE))
        base.append((MI_RCONTROL, DEVICE_UUID + "::" + MI_RCONTROL))
    if st == "ssdp:all":
        picked = base
    else:
        picked = [p for p in base if p[0] == st]
        if not picked:
            # 客户端要的类型不在表里（厂家私有 ST），仍按它要的回一条，
            # LOCATION 给同一份描述
            picked = [(st, DEVICE_UUID + "::" + st)]
    out = []
    for nt, usn in picked:
        out.append(
            "HTTP/1.1 200 OK\r\n"
            "CACHE-CONTROL: max-age=1800\r\n"
            "DATE: %s\r\n"
            "EXT:\r\n"
            "LOCATION: %s\r\n"
            "SERVER: %s\r\n"
            "ST: %s\r\n"
            "USN: %s\r\n"
            "Content-Length: 0\r\n"
            "\r\n"
            % (time.strftime("%a, %d %b %Y %H:%M:%S GMT", time.gmtime()),
               location, SERVER_HEADER, nt, usn)
        )
    return out


# ---------------------------------------------------------------- main

def main():
    global STATE, DEVICE_NAME, HTTP_PORT, AUTO_OPEN
    global MI_MODE, MANUFACTURER, SERVER_HEADER

    ap = argparse.ArgumentParser(
        description="模拟一台 DLNA 电视，用来测投屏")
    ap.add_argument("--port", type=int, default=DEFAULT_PORT,
                    help="HTTP 端口，默认 %d；--mi 模式下自己会换成 %d" % (
                        DEFAULT_PORT, MI_PORT))
    ap.add_argument("--duration", type=float, default=DEFAULT_DURATION,
                    help="假时长（秒），默认 %d" % int(DEFAULT_DURATION))
    ap.add_argument("--name", default=None,
                    help="设备名，投屏列表里显示的文字；--mi 下默认「小米电视」")
    ap.add_argument("--mi", action="store_true",
                    help="模拟小米电视（MIUI TV）：SSDP 带 urn:mi-com:* 私有标识、"
                         "SERVER 头用真机那串、描述里挂 RController 服务、主动广播 ssdp:alive")
    ap.add_argument("--open", action="store_true",
                    help="收到播放地址后自动用 ffplay / vlc 打开")
    ap.add_argument("--no-open", action="store_true",
                    help="不要自动打开播放器（默认检测到 ffplay/vlc 就自动播）")
    args = ap.parse_args()

    HTTP_PORT = args.port
    DEVICE_NAME = args.name
    MI_MODE = bool(args.mi)
    if MI_MODE:
        MANUFACTURER = MI_MANUFACTURER
        SERVER_HEADER = MI_SERVER
        # 小米电视的设备描述挂在 49152，默认端口跟着换，更接近真机
        if args.port == DEFAULT_PORT:
            HTTP_PORT = MI_PORT
        if not DEVICE_NAME:
            DEVICE_NAME = "小米电视"
    elif not DEVICE_NAME:
        DEVICE_NAME = DEFAULT_NAME
    player_name, player_exe = find_player()
    AUTO_OPEN = (not args.no_open) and player_exe is not None
    if args.open:
        AUTO_OPEN = True
    STATE = State(args.duration)

    ips = sorted(local_ips())
    log("=" * 62)
    log(" Fake TV · DLNA MediaRenderer 已启动")
    log(" 模式   : %s" % ("小米电视（MIUI TV）" if MI_MODE else "通用 DLNA 渲染器"))
    log(" 设备名 : %s" % DEVICE_NAME)
    log(" 状态页 : http://%s:%d/" % (ips[0] if ips else "127.0.0.1", HTTP_PORT))
    for ip in ips:
        log("          http://%s:%d/" % (ip, HTTP_PORT))
    log(" 时长   : %s（假数据，只影响进度条比例）" % sec_to_sec_text(args.duration))
    log(" 手机和这台电脑必须在同一个 Wi-Fi / 局域网")
    if MI_MODE:
        log(" 私有标识: %s" % MI_RCONTROL)
        log("           %s" % MI_DEVICE)
    if AUTO_OPEN:
        log(" 画面   : 收到地址后自动用 %s 打开（%s）" % (player_name, player_exe))
    else:
        log(" 画面   : 本程序只模拟「电视接收指令」，自己不渲染画面。")
        log("          装 PotPlayer 或 ffmpeg 后重开本脚本就能自动播：")
        log("            winget install --id=Gyan.FFmpeg -e")
    if is_admin() is False:
        log("")
        log(" 提示：Windows 防火墙默认挡入站，手机可能发现得到设备却点不进去。")
        log("       用管理员 PowerShell 跑一次（只需一次）：")
        log('         New-NetFirewallRule -DisplayName "FakeTV DLNA" -Direction Inbound '
            '-Protocol TCP -LocalPort %d -Action Allow -Profile Any' % HTTP_PORT)
        log('         New-NetFirewallRule -DisplayName "FakeTV SSDP" -Direction Inbound '
            '-Protocol UDP -LocalPort 1900 -Action Allow -Profile Any')
    log("=" * 62)
    log("")

    t = threading.Thread(target=ssdp_thread, args=(HTTP_PORT,), daemon=True)
    t.start()
    threading.Thread(target=notify_thread, args=(HTTP_PORT,), daemon=True).start()

    try:
        srv = ThreadingHTTPServer(("0.0.0.0", HTTP_PORT), Handler)
    except OSError as e:
        log("!! HTTP 端口 %d 起不来：%s" % (HTTP_PORT, e))
        log("   换一个：python fake_tv.py --port 18801")
        sys.exit(2)
    srv.daemon_threads = True
    log("HTTP : 监听 0.0.0.0:%d，等 App 来投屏…" % HTTP_PORT)
    log("")
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        log("")
        log("已停止")
    finally:
        srv.server_close()


def sec_to_sec_text(d):
    d = int(d)
    return "%d 分 %02d 秒" % (d // 60, d % 60)


if __name__ == "__main__":
    main()
