/*
 * Copyright (C) 2018-2023 Velocity Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.velocitypowered.proxy.protocol.netty;

import com.velocitypowered.proxy.protocol.ProtocolUtils;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToMessageEncoder;
import io.papermc.crumple.Crumple;
import io.papermc.crumple.CrumpleBuffers;
import java.util.List;
import net.sunnysmp.proxy.stats.ProxyStats;
import net.sunnysmp.proxy.stats.SideStats;

/**
 * Handler for appending a length for Minecraft packets.
 */
public class MinecraftVarintLengthEncoder extends MessageToMessageEncoder<ByteBuf> {

  private SideStats stats;
  private boolean unflushed;

  @Override
  public void handlerAdded(ChannelHandlerContext ctx) throws Exception {
    stats = ProxyStats.of(ctx.channel());
  }

  @Override
  protected void encode(ChannelHandlerContext ctx, ByteBuf buf,
      List<Object> list) throws Exception {
    final int length = buf.readableBytes();
    final int varintLength = ProtocolUtils.varIntBytes(length);

    final ByteBuf lenBuf = CrumpleBuffers.preferredBuffer(ctx.alloc(), Crumple.cipher(), varintLength);

    ProtocolUtils.writeVarInt(lenBuf, length);
    list.add(lenBuf);
    list.add(buf.retain());

    stats.packetOut(length, varintLength + length);
    unflushed = true;
  }

  @Override
  public void flush(ChannelHandlerContext ctx) throws Exception {
    if (unflushed) {
      unflushed = false;
      stats.flushed();
    }
    ctx.flush();
  }
}
