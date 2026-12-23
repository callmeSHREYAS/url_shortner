package com.shreyas.url_shortner;

import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.shreyas.url_shortner.ha.SqlReadinessService;
import com.shreyas.url_shortner.url.service.ZooKeeperService;

@SpringBootTest
class UrlShortnerApplicationTests {
	@MockitoBean
	private ZooKeeperService zooKeeperService;

	@Autowired
	private SqlReadinessService sqlReadinessService;

	@Test
	void contextLoads() {
		assertFalse(sqlReadinessService.isReady());
	}
}
