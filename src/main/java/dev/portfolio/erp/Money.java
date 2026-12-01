package dev.portfolio.erp;
import java.math.BigInteger;import java.util.*;import com.fasterxml.jackson.databind.JsonNode;
final class Money{
 record Price(Long sale,Long cost,String tax,Integer bps){}
 record Amount(long supply,long tax,long total){}
 static Long value(Object v){return v==null?null:((Number)v).longValue();}
 static Long amount(JsonNode n,boolean nullable){if(n==null||n.isNull()){if(nullable)return null;throw Problem.bad();}if(!n.isIntegralNumber()||!n.canConvertToLong()||n.longValue()<0||n.longValue()>1000000000L)throw Problem.bad();return n.longValue();}
 static Price merge(JsonNode b,Map<String,Object> old,boolean create){
  Long sale=value(old.get("sale_unit_price")),cost=value(old.get("cost_unit_price"));String tax=(String)old.get("tax_type");Integer bps=old.get("tax_rate_bps")==null?null:((Number)old.get("tax_rate_bps")).intValue();
  if(create||b.has("saleUnitPrice")||b.has("taxType")||b.has("taxRateBps")){
   if(!b.has("saleUnitPrice")||!b.has("taxType")||!b.has("taxRateBps"))throw Problem.bad();sale=amount(b.get("saleUnitPrice"),false);tax=ErpService.text(b,"taxType",10,false);
   var rate=b.get("taxRateBps");if(rate==null||!rate.isIntegralNumber()||!rate.canConvertToInt())throw Problem.bad();bps=rate.intValue();
   if(!Set.of("TAXABLE","ZERO","EXEMPT").contains(tax)||tax.equals("TAXABLE")&&(bps<1||bps>10000)||!tax.equals("TAXABLE")&&bps!=0)throw Problem.bad();
  }
  if(b.has("costUnitPrice"))cost=amount(b.get("costUnitPrice"),true);
  return new Price(sale,cost,tax,bps);
 }
 static Amount calculate(long price,int quantity,int bps){
  if(price<0||price>1000000000L||quantity<1||quantity>100000||bps<0||bps>10000)throw Problem.bad();
  long supply=Math.multiplyExact(price,quantity);
  long tax=BigInteger.valueOf(supply).multiply(BigInteger.valueOf(bps)).add(BigInteger.valueOf(5000)).divide(BigInteger.valueOf(10000)).longValueExact();
  return new Amount(supply,tax,Math.addExact(supply,tax));
 }
 static Object visible(Object o,boolean manager){
  if(o instanceof Map<?,?> map){Map<String,Object> r=new LinkedHashMap<>();for(var e:map.entrySet()){String key=e.getKey().toString();if(!manager&&Set.of("costUnitPrice","costAmount","costTotal").contains(key))continue;r.put(key,visible(e.getValue(),manager));}return r;}
  if(o instanceof List<?> list)return list.stream().map(x->visible(x,manager)).toList();return o;
 }
}
