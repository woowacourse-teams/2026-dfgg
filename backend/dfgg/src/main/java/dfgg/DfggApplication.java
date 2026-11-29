package dfgg;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
@ConfigurationPropertiesScan
public class DfggApplication {

	/** 일회성 Batch 실행(#326)에서 Job이 끝나면 그 결과를 종료 코드로 돌려주고 끝낸다. */
	private static final String EXIT_AFTER_RUN = "dfgg.batch.exit-after-run";

	@Bean
	JsonMapper objectMapper() {
		return JsonMapper.builder().build();
	}

	public static void main(String[] args) {
		ConfigurableApplicationContext context = SpringApplication.run(DfggApplication.class, args);
		if (context.getEnvironment().getProperty(EXIT_AFTER_RUN, Boolean.class, false)) {
			System.exit(SpringApplication.exit(context));
		}
	}

}
