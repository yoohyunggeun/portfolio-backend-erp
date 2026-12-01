package dev.portfolio.erp;
import org.springframework.boot.*;import org.springframework.boot.autoconfigure.*;
@SpringBootApplication public class Application{public static void main(String[] args)throws Exception{Guard.check();if(args.length==1&&args[0].equals("--migrate")){Migrate.run();return;}if(args.length==1&&args[0].equals("--bootstrap")){Bootstrap.run();return;}if(args.length!=0)throw new IllegalArgumentException("local_arguments_only");SpringApplication.run(Application.class,args);}}
