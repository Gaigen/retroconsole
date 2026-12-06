package com.retroconsole.network.codec;
import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.core.BlockPos;
import java.util.*;
import java.util.function.*;
/** Bounded primitive codecs; preserve field ordering across loader builds. */
public final class ByteBufCodecs {
 private ByteBufCodecs(){}
 private static <T> StreamCodec<ByteBuf,T> codec(Function<FriendlyByteBuf,T> reader,BiConsumer<FriendlyByteBuf,T> writer){
  return new StreamCodec<>() { public T decode(ByteBuf b){return reader.apply(new FriendlyByteBuf(b));} public void encode(ByteBuf b,T v){writer.accept(new FriendlyByteBuf(b),v);} };
 }
 public static final StreamCodec<ByteBuf,Boolean> BOOL=codec(FriendlyByteBuf::readBoolean,(b,v)->b.writeBoolean(v));
 public static final StreamCodec<ByteBuf,Short> SHORT=codec(FriendlyByteBuf::readShort,(b,v)->b.writeShort(v));
 public static final StreamCodec<ByteBuf,Integer> VAR_INT=codec(FriendlyByteBuf::readVarInt,(b,v)->b.writeVarInt(v));
 public static final StreamCodec<ByteBuf,Long> VAR_LONG=codec(FriendlyByteBuf::readVarLong,(b,v)->b.writeVarLong(v));
 public static final StreamCodec<ByteBuf,BlockPos> BLOCK_POS=BlockPos.STREAM_CODEC;
 public static final StreamCodec<ByteBuf,byte[]> BYTE_ARRAY=byteArray(1048576);
 public static <E extends Enum<E>> StreamCodec<ByteBuf,E> enumValue(E[] values) {
  return codec(b -> {
   int id = b.readVarInt();
   if (id < 0 || id >= values.length) throw new DecoderException("Invalid enum ordinal: " + id);
   return values[id];
  }, (b, value) -> b.writeVarInt(value.ordinal()));
 }
 public static <T> StreamCodec<ByteBuf,List<T>> list(StreamCodec<ByteBuf,T> element, int max) {
  return codec(b -> {
   int size = b.readVarInt();
   if (size < 0 || size > max) throw new DecoderException("Invalid list size: " + size);
   List<T> values = new ArrayList<>(size);
   for (int i = 0; i < size; i++) values.add(element.decode(b));
   return List.copyOf(values);
  }, (b, values) -> {
   if (values.size() > max) throw new EncoderException("List exceeds " + max);
   b.writeVarInt(values.size());
   for (T value : values) element.encode(b, value);
  });
 }
 public static StreamCodec<ByteBuf,String> stringUtf8(int max){return codec(b->b.readUtf(max),(b,v)->b.writeUtf(v,max));}
 public static StreamCodec<ByteBuf,byte[]> byteArray(int max){return codec(b->{int n=b.readVarInt();if(n<0||n>max||n>b.readableBytes())throw new DecoderException("Invalid byte array length: "+n);byte[] bytes=new byte[n];b.readBytes(bytes);return bytes;},(b,v)->{if(v.length>max)throw new EncoderException("Byte array exceeds "+max);b.writeByteArray(v);});}
 public static <T,C extends Collection<T>> StreamCodec<ByteBuf,C> collection(IntFunction<C> factory,StreamCodec<ByteBuf,T> element){
  return codec(b->{int n=b.readVarInt();if(n<0||n>4096)throw new DecoderException("Invalid collection size: "+n); C result=factory.apply(n);for(int i=0;i<n;i++)result.add(element.decode(b));return result;},
   (b,v)->{if(v.size()>4096)throw new EncoderException("Collection too large");b.writeVarInt(v.size());for(T item:v)element.encode(b,item);});
 }
}
